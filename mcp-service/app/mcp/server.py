# Phase 5B (MCP split): MOVED verbatim from agent-brain's app/mcp/server.py.
# Only the "Run from" docstring line changed (agent-brain -> mcp-service).
# Same FastMCP SSE server on :8001, path /sse, same Bearer-auth middleware
# with the same 15-minute token cache (TOKEN_CACHE_TTL_S = 900.0).

"""FastMCP SSE server (contract §4): exposes the 7 tools on :8001, path /sse.

Auth: the server validates the ``Authorization: Bearer`` header once per
connection via Java ``GET /profiles/me`` (validated tokens are cached for
15 minutes, so a reconnect re-validates). Without a valid token the
connection is rejected with 401 — Java-backed tools never run unauthenticated
and never crash on a bad token. The validated token/userId are carried to
the tools via contextvars; the tools themselves live in ``app/mcp/tools.py``
and are shared with the in-process /chat path.

Run from ``mcp-service/``:
    python -m app.mcp.server
Point the MCP Inspector at http://localhost:8001/sse with an
``Authorization: Bearer <token>`` header (Inspector -> Configuration ->
Request Headers).
"""

from __future__ import annotations

import contextvars
import logging
import time
from collections import OrderedDict
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

import uvicorn
from fastmcp import FastMCP

from app.auth import InvalidTokenError, JavaUnavailableError, validate_token
from app.config import settings
from app.java_client import JavaClient
from app.llm import OllamaClient
from app.mcp import tools as mcp_tools
from app.mcp.tools import ToolContext
from app.rag.store import RagStore

logger = logging.getLogger(__name__)

TOKEN_CACHE_TTL_S = 900.0

# F8: bound the token cache so a long-lived server cannot accumulate raw
# bearer tokens without limit. At most this many validated tokens are
# retained; expired entries are evicted on every access and, when the
# cache is full, the oldest entry is evicted first. Raw tokens are
# therefore kept only while they are valid and the cache stays small.
TOKEN_CACHE_MAX_ENTRIES = 1000

_token_var: contextvars.ContextVar[str] = contextvars.ContextVar("mcp_token", default="")
_user_var: contextvars.ContextVar[str] = contextvars.ContextVar("mcp_user_id", default="")

# token -> (user_id, validated_at), insertion-ordered so the oldest entry
# is evicted first when the cache is full.
_TOKEN_CACHE: OrderedDict[str, tuple[str, float]] = OrderedDict()


def _evict_expired(now: float) -> None:
    """Drop every cache entry older than the TTL (the cache is capped at
    1000 entries, so this linear sweep is cheap)."""
    expired = [t for t, (_, at) in _TOKEN_CACHE.items() if now - at >= TOKEN_CACHE_TTL_S]
    for token in expired:
        del _TOKEN_CACHE[token]


async def _validate_cached(token: str) -> str:
    _evict_expired(time.monotonic())
    cached = _TOKEN_CACHE.get(token)
    if cached:
        # Still valid (expired entries were just evicted). Refresh its
        # position so a frequently used token is not evicted as "oldest".
        _TOKEN_CACHE.move_to_end(token)
        return cached[0]
    profile = await validate_token(token, settings.java_base_url)
    user_id = str(profile.get("userId", ""))
    if not user_id:
        raise InvalidTokenError("profile has no userId")
    if len(_TOKEN_CACHE) >= TOKEN_CACHE_MAX_ENTRIES:
        _TOKEN_CACHE.popitem(last=False)  # evict the oldest entry
    _TOKEN_CACHE[token] = (user_id, time.monotonic())
    return user_id


class BearerAuthMiddleware:
    """Pure ASGI middleware: reject /sse requests without a valid Bearer token.

    Pure ASGI (not BaseHTTPMiddleware) so SSE streaming passes through
    untouched. Only paths under /sse are checked.
    """

    def __init__(self, app: object) -> None:
        self.app = app

    async def __call__(self, scope: dict, receive: object, send: object) -> None:  # type: ignore[no-untyped-def]
        if scope.get("type") != "http" or not str(scope.get("path", "")).startswith("/sse"):
            await self.app(scope, receive, send)  # type: ignore[operator]
            return
        headers = {k.lower(): v for k, v in scope.get("headers", [])}
        auth = headers.get(b"authorization", b"").decode("utf-8", "ignore")
        if not auth.startswith("Bearer ") or not auth[len("Bearer ") :].strip():
            await _send_json(send, 401, {"error": "missing Bearer token"})  # type: ignore[arg-type]
            return
        token = auth[len("Bearer ") :].strip()
        try:
            user_id = await _validate_cached(token)
        except InvalidTokenError:
            await _send_json(send, 401, {"error": "invalid token"})  # type: ignore[arg-type]
            return
        except JavaUnavailableError:
            await _send_json(send, 502, {"error": "Java unavailable for token validation"})  # type: ignore[arg-type]
            return
        reset_token = _token_var.set(token)
        reset_user = _user_var.set(user_id)
        try:
            await self.app(scope, receive, send)  # type: ignore[operator]
        finally:
            _token_var.reset(reset_token)
            _user_var.reset(reset_user)


async def _send_json(send: object, status: int, payload: dict[str, str]) -> None:
    import json

    body = json.dumps(payload).encode()
    await send(  # type: ignore[operator]
        {"type": "http.response.start", "status": status, "headers": [(b"content-type", b"application/json")]}
    )
    await send({"type": "http.response.body", "body": body})  # type: ignore[operator]


@asynccontextmanager
async def tool_context() -> AsyncIterator[ToolContext]:
    """Build a fresh ToolContext for one tool invocation and close its
    clients when the invocation finishes, success or failure (F8).

    JavaClient and OllamaClient each hold an httpx client; leaving them
    open leaked a connection per tool call. RagStore opens a psycopg
    connection per operation and closes it itself, so it needs no close
    here. Each client's close runs in its own try/except so one failing
    close cannot mask the other (or the tool's own error).
    """
    token = _token_var.get()
    user_id = _user_var.get()
    if not token or not user_id:
        raise RuntimeError("no validated Bearer token on this MCP connection")
    ctx = ToolContext(
        java=JavaClient(settings.java_base_url, token),
        store=RagStore(settings.database_url),
        llm=OllamaClient(
            base_url=settings.ollama_base_url,
            chat_model=settings.ollama_chat_model,
            embed_model=settings.ollama_embed_model,
            timeout_s=settings.ollama_timeout_s,
        ),
        token=token,
        user_id=user_id,
    )
    try:
        yield ctx
    finally:
        for name, client in (("java", ctx.java), ("llm", ctx.llm)):
            try:
                await client.aclose()
            except Exception:  # close must never fail the call
                logger.warning("tool_context: failed to close %s client", name)


mcp = FastMCP("epitomejob-coach")


@mcp.tool
async def search_jobs(
    query: str | None = None,
    location: str | None = None,
    workType: str | None = None,
    sponsorsH1b: bool | None = None,
    limit: int = 10,
) -> list[dict[str, object]]:
    """Search jobs via the Java backend (GET /jobs). limit default 10, max 20."""
    async with tool_context() as ctx:
        return await mcp_tools.search_jobs(
            ctx,
            query=query,
            location=location,
            work_type=workType,
            sponsors_h1b=sponsorsH1b,
            limit=limit,
        )


@mcp.tool
async def parse_resume(resumeId: str) -> dict[str, object]:
    """Read a resume's parsed text (first 4000 chars) via Java GET /resumes/{id}/text."""
    async with tool_context() as ctx:
        return await mcp_tools.parse_resume(ctx, resumeId)


@mcp.tool
async def match_score(jobId: str) -> dict[str, object]:
    """Get the match score, reasons and gaps for a job via Java GET /matches/{jobId}."""
    async with tool_context() as ctx:
        return await mcp_tools.match_score(ctx, jobId)


@mcp.tool
async def ask_docs(query: str, topK: int = 5) -> dict[str, object]:
    """Ask the RAG index (hybrid vector + lexical, RRF). Returns matching chunks."""
    async with tool_context() as ctx:
        return await mcp_tools.ask_docs(ctx, query, top_k=topK)


@mcp.tool
async def update_profile(fields: dict[str, object]) -> dict[str, object]:
    """Propose a profile update as a Java approval (UPDATE_PROFILE). Never writes directly."""
    async with tool_context() as ctx:
        return await mcp_tools.update_profile(ctx, fields)


@mcp.tool
async def draft_application(jobId: str, resumeId: str | None = None) -> dict[str, object]:
    """Draft an application grounded in resume + job + profile, proposed as a Java approval (DRAFT_APPLICATION)."""
    async with tool_context() as ctx:
        return await mcp_tools.draft_application(ctx, jobId, resumeId)


@mcp.tool
async def apply_to_job(jobId: str, resumeId: str | None = None) -> dict[str, object]:
    """Propose a job application as a Java approval (MARK_AS_APPLIED). Never applies directly."""
    async with tool_context() as ctx:
        return await mcp_tools.apply_to_job(ctx, jobId, resumeId)


def create_app():  # type: ignore[no-untyped-def]
    """Starlette app serving FastMCP over SSE at /sse, behind Bearer auth."""
    inner = mcp.http_app(path="/sse", transport="sse")
    return BearerAuthMiddleware(inner)


app = create_app()


def main() -> None:
    logger.info("FastMCP SSE server on :%s/sse", settings.mcp_port)
    uvicorn.run(app, host="0.0.0.0", port=settings.mcp_port)


if __name__ == "__main__":
    main()
