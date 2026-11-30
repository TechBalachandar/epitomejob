"""Agent-brain FastAPI app (contract §2). Port 8000.

Endpoints: GET /health, POST /chat, POST /rag/index, POST /rag/query.
Every endpoint requires ``Authorization: Bearer <user token>``; the token
is validated via Java GET /profiles/me and the userId comes from that
validated profile (a body userId that differs returns 401).
/chat uses Temporal when reachable, in-process fallback otherwise (§7).
"""

from __future__ import annotations

import asyncio
import hashlib
import logging
import re
import uuid
from contextlib import asynccontextmanager
from dataclasses import dataclass

from fastapi import FastAPI, Header, HTTPException, Request, Response
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.auth import InvalidTokenError, JavaUnavailableError, validate_token
from app.config import settings
from app.correlation import (
    REQUEST_ID_HEADER,
    install_request_id_logging,
    reset_request_id,
    set_request_id,
)
from app.graph.copilot import run_copilot
from app.graph.supervisor import CoachDeps, run_coach
from app.java_client import JavaClient, JavaClientError
from app.llm import OllamaClient
from app.rag.chunking import chunk_document
from app.rag.store import RagChunk, RagStore
from app.temporal.request_store import ChatRequestStore, ClaimResult

logger = logging.getLogger(__name__)

# Gate 3: the /chat request id rides in log records as record.request_id
# (see app/correlation.py). Idempotent; safe on every import.
install_request_id_logging()

MAX_INDEX_TEXT_CHARS = 200_000
# A client request id must fit in a Temporal workflow id
# (coach-<userId>-<requestId>) and stay readable in logs.
MAX_REQUEST_ID_CHARS = 128


@asynccontextmanager
async def lifespan(app: FastAPI):  # type: ignore[no-untyped-def]
    """Apply the agent-brain Postgres schema once at startup (vault +
    chat-request tables) and purge expired/stale rows. Best-effort:
    when Postgres is down the service still boots and the vault /
    request-store operations fail closed at call time.

    The vault key is NOT best-effort: encryption is mandatory, so a
    missing/invalid TOKEN_VAULT_KEY fails startup loudly here, before
    any request is served.
    """
    from app.db_schema import run_startup_maintenance
    from app.temporal.token_vault import validate_vault_key

    validate_vault_key()
    await asyncio.to_thread(run_startup_maintenance)
    yield


app = FastAPI(title="EpitomeJob Agent Brain (W3)", version="3.0.0", lifespan=lifespan)

_llm: OllamaClient | None = None
_store: RagStore | None = None


def get_llm() -> OllamaClient:
    global _llm
    if _llm is None:
        _llm = OllamaClient(
            base_url=settings.ollama_base_url,
            chat_model=settings.ollama_chat_model,
            embed_model=settings.ollama_embed_model,
            timeout_s=settings.ollama_timeout_s,
        )
    return _llm


_copilot_llm: OllamaClient | None = None


def get_copilot_llm() -> OllamaClient:
    """Ollama client for the Resume Builder Co-Pilot.

    Uses the small, fast `ollama_copilot_model` (default: the chat model)
    instead of the 8B chat model, because a multi-option cover-letter
    generation is far too slow on the 8B model on a CPU-only Mac.
    """
    global _copilot_llm
    if _copilot_llm is None:
        _copilot_llm = OllamaClient(
            base_url=settings.ollama_base_url,
            chat_model=settings.ollama_copilot_model,
            embed_model=settings.ollama_embed_model,
            timeout_s=settings.ollama_timeout_s,
        )
    return _copilot_llm


def get_store() -> RagStore:
    global _store
    if _store is None:
        _store = RagStore(settings.database_url)
    return _store


# -- request/response models (contract §2) -------------------------------
class ChatRequest(BaseModel):
    message: str
    userId: str
    # Client-generated idempotency key for this request (Gate 1, P0).
    # Also accepted as the X-Request-Id header, which wins over the
    # body field. When absent the server generates a UUID. The same id
    # replays/resumes the same workflow; a new id always starts a new
    # workflow, even for identical message text.
    requestId: str | None = None


class CitationOut(BaseModel):
    docId: str
    chunk: str
    score: float
    source: str


class ActionOut(BaseModel):
    type: str
    status: str
    approvalId: str | None = None
    detail: str = ""


class ChatResponse(BaseModel):
    reply: str
    citations: list[CitationOut] = []
    actions: list[ActionOut] = []
    specialistsUsed: list[str] = []
    # F5: set only when the Temporal workflow is still running after the
    # HTTP wait timed out (or the result fetch failed after the workflow
    # was accepted). The client must retry with the SAME request id:
    # the retry replays/resumes this workflow instead of starting a
    # duplicate. Omitted (None) on every completed turn.
    pendingWorkflowId: str | None = None


class HealthResponse(BaseModel):
    status: str = "ok"
    ollama: str
    temporal: str


class RagIndexRequest(BaseModel):
    docId: str
    ownerType: str
    ownerId: str
    text: str
    metadata: dict[str, object] = Field(default_factory=dict)


class RagQueryRequest(BaseModel):
    query: str
    topK: int = 5


class CopilotRequest(BaseModel):
    active_section: str
    user_context: str
    target_jd: str | None = None
    resume_state: dict[str, object] = Field(default_factory=dict)


class CopilotOptionOut(BaseModel):
    option_id: int
    angle_tag: str
    content: list[str]
    missing_placeholders: list[str] = []
    ats_keywords_used: list[str] = []


class CopilotRenderedPatchOut(BaseModel):
    target_block_id: str
    applied_content: str | None = None


class CopilotResponse(BaseModel):
    ui_message: str
    active_section: str
    action_type: str
    options: list[CopilotOptionOut] = []
    rendered_patch: CopilotRenderedPatchOut
    suggested_next_step: str


class RagChunkOut(BaseModel):
    docId: str
    text: str
    score: float
    source: str


# -- auth ----------------------------------------------------------------
async def _authenticate(authorization: str | None) -> tuple[str, str]:
    """Return (token, userId). 401 on a bad token, 502 when Java is down."""
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="missing Bearer token")
    token = authorization[len("Bearer ") :].strip()
    if not token:
        raise HTTPException(status_code=401, detail="missing Bearer token")
    try:
        profile = await validate_token(token, settings.java_base_url)
    except InvalidTokenError as exc:
        raise HTTPException(status_code=401, detail=str(exc)) from exc
    except JavaUnavailableError as exc:
        raise HTTPException(status_code=502, detail=str(exc)) from exc
    user_id = str(profile.get("userId", ""))
    if not user_id:
        raise HTTPException(status_code=401, detail="profile has no userId")
    return token, user_id


async def _temporal_is_up() -> bool:
    if not settings.temporal_enabled:
        return False
    try:
        from temporalio.client import Client

        # NOTE: temporalio 1.36 Client has no close() — the channel is
        # released when the client is garbage-collected. Do NOT re-add a
        # close() call here: it raises AttributeError and the probe reports
        # Temporal as down even though the server is up.
        await asyncio.wait_for(Client.connect(settings.temporal_address), timeout=2.0)
        return True
    except Exception as exc:
        logger.debug("Temporal probe failed: %s", exc)
        return False


@dataclass
class TemporalOutcome:
    """Result of attempting a Temporal chat run.

    status "done": ``result`` holds the ChatResponse dict.
    status "pending": the workflow was started and is still running after
    the HTTP wait timed out — ``workflow_id`` names it. The caller must
    NOT run in-process, or the workflow and the fallback would both
    execute (and could both propose an approval).
    status "unavailable": no workflow was started, so an in-process
    fallback is safe (no duplication possible).
    """

    status: str  # "done" | "pending" | "unavailable"
    result: dict[str, object] | None = None
    workflow_id: str | None = None


_SAFE_REQUEST_ID = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")


def _message_hash(message: str) -> str:
    """Stable hash of the normalized message, stored with the request
    row so a request id reused with different text is caught (409)."""
    return hashlib.sha256(message.strip().lower().encode("utf-8")).hexdigest()


def _coach_workflow_id(user_id: str, request_id: str) -> str:
    """Workflow id: request idempotency, NOT message identity (Gate 1, P0).

    The old id — ``coach-<userId>-<sha256(message)[:16]>`` — made a
    repeat question reuse a finished workflow and return its stale
    result. Now the id is ``coach-<userId>-<requestId>``: the same
    request id maps to the same workflow (a retry replays/resumes it),
    while a new request id starts a new workflow even for identical
    text. A request id with characters unsafe for a workflow id is
    replaced by its hash, so a client can send any string.
    """
    safe = request_id if _SAFE_REQUEST_ID.match(request_id) else _message_hash(request_id)[:32]
    return f"coach-{user_id}-{safe}"


def _resolve_request_id(body_request_id: str | None, header_request_id: str | None) -> str | None:
    """Pick the request id for this call: the ``X-Request-Id`` header
    wins over the body ``requestId`` (the backend's tracing convention).
    A blank value counts as absent (the server generates a UUID);
    an overlong one is a 400."""
    raw = header_request_id if header_request_id is not None else body_request_id
    if raw is None:
        return None
    request_id = raw.strip()
    if not request_id:
        return None
    if len(request_id) > MAX_REQUEST_ID_CHARS:
        raise HTTPException(
            status_code=400,
            detail=f"requestId must be at most {MAX_REQUEST_ID_CHARS} characters",
        )
    return request_id


_request_store: ChatRequestStore | None = None


def get_request_store() -> ChatRequestStore:
    """Process-local singleton over the durable request ledger.
    Construction never touches the DB; a down/missing table surfaces
    as an error from ``claim``/``complete`` and is handled there."""
    global _request_store
    if _request_store is None:
        _request_store = ChatRequestStore(settings.database_url)
    return _request_store


async def _run_via_temporal(
    message: str, user_id: str, token: str, request_id: str | None = None
) -> TemporalOutcome | None:
    """Run the chat through Temporal.

    Returns a TemporalOutcome; None is treated the same as "unavailable"
    by the caller (kept for the tests that stub this function).

    Idempotency (Gate 1, P0): the request is claimed in the durable
    ledger first. A ``done`` claim replays the stored result without
    touching Temporal; an ``in_flight`` claim resumes that workflow's
    handle. A request id reused with different text is a 409.

    No second execution (Gate 1, P0): once a workflow has been
    accepted (``workflow_started``), every later failure returns
    "pending" with the workflow id — never "unavailable", which would
    let the caller run ``run_coach`` in-process while the workflow
    also runs. Only a failure *before* the workflow starts (Temporal
    connect, vault put) returns "unavailable". One exception: the
    workflow itself terminally failed (``WorkflowFailureError``) — then
    nothing is live, the row is marked failed so the same request id
    may start a fresh run, and "unavailable" is safe.
    """
    if not settings.temporal_enabled:
        return TemporalOutcome(status="unavailable")
    request_id = request_id or str(uuid.uuid4())
    workflow_id = _coach_workflow_id(user_id, request_id)
    message_hash = _message_hash(message)
    claim: ClaimResult | None = None
    try:
        claim = await asyncio.to_thread(get_request_store().claim, user_id, request_id, workflow_id, message_hash)
    except Exception:  # ledger down: Temporal still dedupes by workflow id
        logger.warning(
            "chat request ledger unavailable request_id=%s; proceeding without durable idempotency",
            request_id,
            exc_info=True,
        )
        claim = None
    if claim is not None and not claim.is_new:
        if claim.message_hash != message_hash:
            raise HTTPException(
                status_code=409,
                detail="requestId already used with a different message",
            )
        if claim.status == "done" and claim.result is not None:
            return TemporalOutcome(status="done", result=claim.result)
        # in_flight: resume the live run below instead of starting one.
    workflow_started = False
    try:
        from temporalio.client import Client, WorkflowFailureError
        from temporalio.common import WorkflowIDReusePolicy
        from temporalio.exceptions import WorkflowAlreadyStartedError

        from app.temporal.token_vault import get_vault
        from app.temporal.workflows import CoachChatInput, CoachWorkflow

        client = await asyncio.wait_for(Client.connect(settings.temporal_address), timeout=5.0)
        # NOTE: temporalio 1.36 Client has no close() — do NOT add one here.
        # The old finally: await client.close() raised AttributeError after
        # every run and discarded the workflow result, forcing a fallback.
        resume = claim is not None and not claim.is_new
        if resume:
            handle = client.get_workflow_handle(workflow_id)
            workflow_started = True
        else:
            # F4: the raw token never enters the workflow input — it goes in
            # the server-side vault and only the opaque vault_id travels.
            vault_id = get_vault().put(user_id, token)
            try:
                handle = await client.start_workflow(
                    CoachWorkflow.run,
                    CoachChatInput(message=message, user_id=user_id, vault_id=vault_id),
                    id=workflow_id,
                    task_queue="coach-queue",
                    id_reuse_policy=WorkflowIDReusePolicy.ALLOW_DUPLICATE_FAILED_ONLY,
                )
                workflow_started = True
            except WorkflowAlreadyStartedError:
                # Same request id, run already live (or finished):
                # reuse it instead of starting a duplicate.
                workflow_started = True
                handle = client.get_workflow_handle(workflow_id)
        try:
            result = await asyncio.wait_for(handle.result(), timeout=settings.ollama_timeout_s)
        except TimeoutError:
            # The workflow is still running. Do NOT fall back in-process:
            # it may still propose an approval, and a second execution
            # would duplicate it. Return pending instead.
            logger.warning(
                "Temporal /chat timed out waiting for %s request_id=%s — returning pending",
                workflow_id,
                request_id,
            )
            return TemporalOutcome(status="pending", workflow_id=workflow_id)
        except WorkflowFailureError:
            # The workflow ran and terminally failed: nothing is live, so
            # an in-process fallback is safe, and the row is marked failed
            # so a retry with the same request id starts a fresh run.
            logger.warning("Temporal workflow %s failed terminally request_id=%s", workflow_id, request_id)
            if claim is not None:
                try:
                    await asyncio.to_thread(get_request_store().mark_failed, user_id, request_id)
                except Exception:  # best-effort bookkeeping
                    logger.warning(
                        "marking chat request failed failed request_id=%s",
                        request_id,
                        exc_info=True,
                    )
            return TemporalOutcome(status="unavailable")
        except Exception:
            # result() failed AFTER the workflow was accepted (e.g. the
            # result RPC broke): the workflow may still be running, so
            # NEVER fall back in-process — return pending instead.
            logger.warning(
                "Temporal /chat result fetch failed after %s started request_id=%s — returning pending",
                workflow_id,
                request_id,
                exc_info=True,
            )
            return TemporalOutcome(status="pending", workflow_id=workflow_id)
        if claim is not None:
            try:
                await asyncio.to_thread(get_request_store().complete, user_id, request_id, result)
            except Exception:  # the result is already in hand
                logger.warning("persisting chat result failed request_id=%s", request_id, exc_info=True)
        return TemporalOutcome(status="done", result=result)  # type: ignore[arg-type]
    except HTTPException:
        raise
    except Exception as exc:  # pre-start failure: fallback is safe
        if workflow_started:
            # Accepted, then something else broke (after start, outside
            # the result wait): still never trigger a second execution.
            logger.warning(
                "Temporal /chat failed after workflow %s started request_id=%s — returning pending",
                workflow_id,
                request_id,
                exc_info=True,
            )
            return TemporalOutcome(status="pending", workflow_id=workflow_id)
        logger.warning(
            "Temporal /chat unavailable, falling back in-process request_id=%s: %s",
            request_id,
            exc,
        )
        return TemporalOutcome(status="unavailable")


def _deps_for(token: str) -> CoachDeps:
    return CoachDeps(
        java=JavaClient(settings.java_base_url, token),
        llm=get_llm(),
        store=get_store(),
    )


# -- endpoints -----------------------------------------------------------
@app.get("/health", response_model=HealthResponse)
async def health() -> HealthResponse:
    ollama_up = await get_llm().probe()
    temporal_up = await _temporal_is_up()
    return HealthResponse(
        status="ok",
        ollama="up" if ollama_up else "down",
        temporal="up" if temporal_up else "down",
    )


@app.post("/chat", response_model=ChatResponse, response_model_exclude_none=True)
async def chat(
    req: ChatRequest,
    response: Response,
    authorization: str | None = Header(default=None),
    x_request_id: str | None = Header(default=None),
) -> ChatResponse:
    if not req.message or not req.message.strip():
        raise HTTPException(status_code=400, detail="message must not be empty")
    request_id = _resolve_request_id(req.requestId, x_request_id)
    # Correlation id (Gate 3): the resolved id — or a fresh UUID when the
    # client sent none — is this turn's id in the logs and in the Temporal
    # workflow id. Resolving it here (instead of letting _run_via_temporal
    # generate its own) keeps the logs and the workflow on the same id.
    # The id is echoed on the response so the caller can quote it when
    # reporting a failure, and it is the same X-Request-Id the backend
    # forwards from its own TraceIdFilter.
    effective_request_id = request_id or str(uuid.uuid4())
    response.headers[REQUEST_ID_HEADER] = effective_request_id
    reset_token = set_request_id(effective_request_id)
    try:
        token, user_id = await _authenticate(authorization)
        if req.userId != user_id:
            raise HTTPException(status_code=401, detail="userId does not match the token")
        logger.info("chat request_id=%s user_id=%s", effective_request_id, user_id)
        try:
            outcome = await _run_via_temporal(req.message, user_id, token, request_id=effective_request_id)
            if outcome is not None and outcome.status == "pending":
                # F5: the workflow is still running. Tell the client to retry
                # later with the SAME request id (a new id would start a
                # second workflow) instead of running a second copy in-process.
                logger.warning(
                    "chat pending request_id=%s workflow_id=%s",
                    effective_request_id,
                    outcome.workflow_id,
                )
                return ChatResponse(
                    reply=(
                        "Your Coach is still working on that — it is taking longer "
                        "than usual. Send the same request again (same request id) "
                        "in a moment and I will pick up where it left off."
                    ),
                    pendingWorkflowId=outcome.workflow_id,
                )
            if outcome is not None and outcome.status == "done" and outcome.result is not None:
                return ChatResponse(**outcome.result)  # type: ignore[arg-type]
            result = await run_coach(req.message, user_id, token, _deps_for(token))
            return ChatResponse(**result)  # type: ignore[arg-type]
        except (InvalidTokenError, JavaUnavailableError) as exc:
            raise HTTPException(status_code=502, detail=str(exc)) from exc
        except HTTPException:
            raise
        except Exception as exc:
            logger.exception("chat failed request_id=%s", effective_request_id)
            return JSONResponse(
                status_code=500,
                content={"code": "CHAT_FAILED", "message": str(exc)[:300]},
            )  # type: ignore[return-value]
    finally:
        reset_request_id(reset_token)


@app.post("/resume-builder/copilot", response_model=CopilotResponse)
async def resume_builder_copilot(
    req: CopilotRequest, authorization: str | None = Header(default=None)
) -> CopilotResponse:
    """Resume Builder Co-Pilot: one section/block at a time, 3-5 options.

    Auth is the same path as /chat (Bearer token validated via Java
    GET /profiles/me). The Java builder service forwards the user's token.
    Ollama down never 500s: the Co-Pilot returns a safe REQUEST_METRICS
    JSON instead.
    """
    if not req.active_section or not req.active_section.strip():
        raise HTTPException(status_code=400, detail="active_section must not be empty")
    if not req.user_context or not req.user_context.strip():
        raise HTTPException(status_code=400, detail="user_context must not be empty")
    token, user_id = await _authenticate(authorization)
    _ = (token, user_id)
    try:
        result = await run_copilot(
            req.active_section, req.user_context, req.target_jd, req.resume_state, get_copilot_llm()
        )
        return CopilotResponse(**result)  # type: ignore[arg-type]
    except HTTPException:
        raise
    except Exception as exc:
        logger.exception("resume-builder copilot failed")
        return JSONResponse(
            status_code=500,
            content={"code": "COPILOT_FAILED", "message": str(exc)[:300]},
        )  # type: ignore[return-value]


@app.post("/rag/index", status_code=201)
async def rag_index(req: RagIndexRequest, authorization: str | None = Header(default=None)) -> dict[str, object]:
    token, _ = await _authenticate(authorization)
    if len(req.text) > MAX_INDEX_TEXT_CHARS:
        raise HTTPException(status_code=400, detail="text over 200,000 chars")
    if req.ownerType not in ("job", "resume"):
        raise HTTPException(status_code=400, detail="ownerType must be 'job' or 'resume'")
    if req.docId != f"{req.ownerType}:{req.ownerId}":
        raise HTTPException(status_code=400, detail="docId must be '<ownerType>:<ownerId>'")
    java = JavaClient(settings.java_base_url, token)
    if req.ownerType == "resume":
        # The token's user must own the document: resume must be in their list.
        try:
            resumes = await java.list_resumes()
        except JavaUnavailableError as exc:
            raise HTTPException(status_code=502, detail=str(exc)) from exc
        if req.ownerId not in {str(r.get("id")) for r in resumes}:
            raise HTTPException(status_code=404, detail="resume not found for this user")
    if req.ownerType == "job":
        # F7: a job document is shared — it must exist in the authoritative
        # backend before anyone may (re)index it. Without this check any
        # authenticated user could overwrite any job's RAG content.
        try:
            await java.get_job(req.ownerId)
        except JavaClientError as exc:
            if exc.status == 404:
                raise HTTPException(status_code=404, detail="job not found") from exc
            raise HTTPException(status_code=502, detail=str(exc)) from exc
        except JavaUnavailableError as exc:
            raise HTTPException(status_code=502, detail=str(exc)) from exc
    chunks = chunk_document(req.text)
    if not chunks:
        return {"docId": req.docId, "chunks": 0}
    llm = get_llm()
    embeddings = await llm.embed([c.text for c in chunks])
    if embeddings is None:
        raise HTTPException(status_code=503, detail="Ollama embeddings unavailable")
    try:
        # F10: the store is sync psycopg — run it off the event loop.
        count = await asyncio.to_thread(
            get_store().replace_document,
            req.ownerType,
            req.ownerId,
            [(c.index, c.text) for c in chunks],
            embeddings,
            req.metadata,
        )
    except Exception as exc:
        logger.exception("rag index failed")
        return JSONResponse(status_code=500, content={"code": "RAG_INDEX_FAILED", "message": str(exc)[:300]})  # type: ignore[return-value]
    return {"docId": req.docId, "chunks": count}


@app.post("/rag/query")
async def rag_query(req: RagQueryRequest, authorization: str | None = Header(default=None)) -> dict[str, object]:
    token, user_id = await _authenticate(authorization)
    _ = user_id
    top_k = max(1, min(req.topK, 10))
    if not req.query or not req.query.strip():
        raise HTTPException(status_code=400, detail="query must not be empty")
    # Tenant isolation (P0): only the caller's own resumes + public jobs.
    # The resume ids come from the Java backend (the caller's own list).
    # If Java is unreachable we cannot verify ownership, so fail closed
    # to job-only results rather than risk leaking another user's resume.
    try:
        java = JavaClient(settings.java_base_url, token)
        resumes = await java.list_resumes()
        resume_ids = frozenset(str(r.get("id")) for r in resumes if r.get("id"))
    except JavaUnavailableError:
        resume_ids = frozenset()
    llm = get_llm()
    embeddings = await llm.embed([req.query])
    if embeddings is None:
        # Ollama down: zero hits, never an error for this endpoint.
        return {"chunks": []}
    try:
        # F10: the store is sync psycopg — run it off the event loop.
        chunks: list[RagChunk] = await asyncio.to_thread(
            get_store().query_hybrid,
            req.query,
            embeddings[0],
            top_k=top_k,
            resume_ids=resume_ids,
        )
    except Exception as exc:
        logger.exception("rag query failed")
        return JSONResponse(status_code=500, content={"code": "RAG_QUERY_FAILED", "message": str(exc)[:300]})  # type: ignore[return-value]
    return {"chunks": [{"docId": c.doc_id, "text": c.text, "score": c.score, "source": c.source} for c in chunks]}


@app.exception_handler(Exception)
async def _unhandled(request: Request, exc: Exception) -> JSONResponse:
    logger.exception("unhandled error on %s", request.url.path)
    return JSONResponse(status_code=500, content={"code": "INTERNAL_ERROR", "message": str(exc)[:300]})


# -- Quester (chief QA tester agent) ---------------------------------------
# BEGIN QUESTER WIRING (Quester worker, 2026-11-14). Delimited block: the
# parallel Resume Builder work may also edit this file — keep this block
# intact and re-apply it after their change if it conflicts. Quester's
# only touchpoints here are this import and the include_router line below;
# all Quester code lives under app/quester/.
from app.quester.router import router as quester_router  # noqa: E402

app.include_router(quester_router)
# END QUESTER WIRING
