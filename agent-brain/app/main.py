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
import json
import logging
from dataclasses import dataclass

import httpx
from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.auth import InvalidTokenError, JavaUnavailableError, validate_token
from app.config import settings
from app.graph.copilot import run_copilot
from app.graph.supervisor import CoachDeps, run_coach
from app.java_client import JavaClient, JavaClientError
from app.llm import OllamaClient
from app.rag.chunking import chunk_document
from app.rag.store import RagChunk, RagStore

logger = logging.getLogger(__name__)

MAX_INDEX_TEXT_CHARS = 200_000

app = FastAPI(title="EpitomeJob Agent Brain (W3)", version="3.0.0")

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
    # HTTP wait timed out. The client can retry; the workflow id is the
    # idempotency key, so a retry reuses the same run instead of starting
    # a duplicate. Omitted (None) on every completed turn.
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
        await asyncio.wait_for(
            Client.connect(settings.temporal_address), timeout=2.0
        )
        return True
    except Exception as exc:  # noqa: BLE001 - any failure means "down"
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


def _coach_workflow_id(user_id: str, message: str) -> str:
    """Deterministic workflow id: the idempotency key (F5).

    The same user asking the same thing maps to the same id, so a retry
    reuses the in-flight (or already finished) run instead of starting a
    second one that could propose a duplicate approval. Combined with
    ``ALLOW_DUPLICATE_FAILED_ONLY``, a genuinely failed run may still be
    retried with a fresh start.
    """
    digest = hashlib.sha256(message.strip().lower().encode("utf-8")).hexdigest()[:16]
    return f"coach-{user_id}-{digest}"


async def _run_via_temporal(message: str, user_id: str, token: str) -> TemporalOutcome | None:
    """Run the chat through Temporal.

    Returns a TemporalOutcome; None is treated the same as "unavailable"
    by the caller (kept for the tests that stub this function).
    """
    if not settings.temporal_enabled:
        return TemporalOutcome(status="unavailable")
    try:
        from temporalio.client import Client
        from temporalio.common import WorkflowIdReusePolicy
        from temporalio.exceptions import WorkflowAlreadyStartedError

        from app.temporal.token_vault import get_vault
        from app.temporal.workflows import CoachChatInput, CoachWorkflow

        client = await asyncio.wait_for(
            Client.connect(settings.temporal_address), timeout=5.0
        )
        # NOTE: temporalio 1.36 Client has no close() — do NOT add one here.
        # The old finally: await client.close() raised AttributeError after
        # every run and discarded the workflow result, forcing a fallback.
        # F4: the raw token never enters the workflow input — it goes in
        # the server-side vault and only the opaque vault_id travels.
        vault_id = get_vault().put(user_id, token)
        workflow_id = _coach_workflow_id(user_id, message)
        try:
            handle = await client.start_workflow(
                CoachWorkflow.run,
                CoachChatInput(message=message, user_id=user_id, vault_id=vault_id),
                id=workflow_id,
                task_queue="coach-queue",
                id_reuse_policy=WorkflowIdReusePolicy.ALLOW_DUPLICATE_FAILED_ONLY,
            )
        except WorkflowAlreadyStartedError:
            # Same user, same message, run already live (or finished):
            # reuse it instead of starting a duplicate.
            handle = client.get_workflow_handle(workflow_id)
        try:
            result = await asyncio.wait_for(handle.result(), timeout=settings.ollama_timeout_s)
        except asyncio.TimeoutError:
            # The workflow is still running. Do NOT fall back in-process:
            # it may still propose an approval, and a second execution
            # would duplicate it. Return pending instead.
            logger.warning(
                "Temporal /chat timed out waiting for %s — returning pending", workflow_id
            )
            return TemporalOutcome(status="pending", workflow_id=workflow_id)
        return TemporalOutcome(status="done", result=result)  # type: ignore[arg-type]
    except Exception as exc:  # noqa: BLE001 - no workflow started: fallback is safe
        logger.warning("Temporal /chat unavailable, falling back in-process: %s", exc)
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
async def chat(req: ChatRequest, authorization: str | None = Header(default=None)) -> ChatResponse:
    if not req.message or not req.message.strip():
        raise HTTPException(status_code=400, detail="message must not be empty")
    token, user_id = await _authenticate(authorization)
    if req.userId != user_id:
        raise HTTPException(status_code=401, detail="userId does not match the token")
    try:
        outcome = await _run_via_temporal(req.message, user_id, token)
        if outcome is not None and outcome.status == "pending":
            # F5: the workflow is still running. Tell the client to retry
            # later (same message reuses the same workflow id) instead of
            # running a second copy in-process.
            return ChatResponse(
                reply=(
                    "Your Coach is still working on that — it is taking longer "
                    "than usual. Ask again in a moment and I will pick up "
                    "where it left off."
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
    except Exception as exc:  # noqa: BLE001
        logger.exception("chat failed")
        return JSONResponse(
            status_code=500,
            content={"code": "CHAT_FAILED", "message": str(exc)[:300]},
        )  # type: ignore[return-value]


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
    except Exception as exc:  # noqa: BLE001
        logger.exception("resume-builder copilot failed")
        return JSONResponse(
            status_code=500,
            content={"code": "COPILOT_FAILED", "message": str(exc)[:300]},
        )  # type: ignore[return-value]


@app.post("/rag/index", status_code=201)
async def rag_index(
    req: RagIndexRequest, authorization: str | None = Header(default=None)
) -> dict[str, object]:
    token, user_id = await _authenticate(authorization)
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
    except Exception as exc:  # noqa: BLE001
        logger.exception("rag index failed")
        return JSONResponse(
            status_code=500, content={"code": "RAG_INDEX_FAILED", "message": str(exc)[:300]}
        )  # type: ignore[return-value]
    return {"docId": req.docId, "chunks": count}


@app.post("/rag/query")
async def rag_query(
    req: RagQueryRequest, authorization: str | None = Header(default=None)
) -> dict[str, object]:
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
    except Exception as exc:  # noqa: BLE001
        logger.exception("rag query failed")
        return JSONResponse(
            status_code=500, content={"code": "RAG_QUERY_FAILED", "message": str(exc)[:300]}
        )  # type: ignore[return-value]
    return {
        "chunks": [
            {"docId": c.doc_id, "text": c.text, "score": c.score, "source": c.source}
            for c in chunks
        ]
    }


@app.exception_handler(Exception)
async def _unhandled(request: Request, exc: Exception) -> JSONResponse:
    logger.exception("unhandled error on %s", request.url.path)
    return JSONResponse(
        status_code=500, content={"code": "INTERNAL_ERROR", "message": str(exc)[:300]}
    )


# -- Quester (chief QA tester agent) ---------------------------------------
# BEGIN QUESTER WIRING (Quester worker, 2026-11-14). Delimited block: the
# parallel Resume Builder work may also edit this file — keep this block
# intact and re-apply it after their change if it conflicts. Quester's
# only touchpoints here are this import and the include_router line below;
# all Quester code lives under app/quester/.
from app.quester.router import router as quester_router

app.include_router(quester_router)
# END QUESTER WIRING
