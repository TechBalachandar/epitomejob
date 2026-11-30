"""mcp-service smoke tests (Phase 5B).

No Java, Ollama or Postgres needed:
- the 7 tools are registered on the FastMCP object with exactly the
  contract names;
- /sse rejects requests without a Bearer token (401) and never reaches
  the tools unauthenticated.
A live check (valid token -> SSE stream, tool calls against Java) is a
Mac/compose job, not a unit test.
"""

from __future__ import annotations

import time
from typing import Any, cast

import httpx
import pytest

from app.mcp import server as server_mod
from app.mcp import tools as mcp_tools

EXPECTED_TOOLS = {
    "search_jobs",
    "parse_resume",
    "match_score",
    "ask_docs",
    "update_profile",
    "draft_application",
    "apply_to_job",
}


async def test_all_seven_tools_registered() -> None:
    tools = await server_mod.mcp.list_tools()
    assert {t.name for t in tools} == EXPECTED_TOOLS


def test_tool_functions_importable_from_mcp_tools() -> None:
    for name in EXPECTED_TOOLS:
        assert callable(getattr(mcp_tools, name)), name


def test_token_cache_ttl_is_15_minutes() -> None:
    assert server_mod.TOKEN_CACHE_TTL_S == 900.0


async def test_sse_rejects_missing_bearer_token() -> None:
    app = server_mod.create_app()
    transport = httpx.ASGITransport(app=cast(Any, app))
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        resp = await client.get("/sse")
        assert resp.status_code == 401
        assert resp.json() == {"error": "missing Bearer token"}
        resp = await client.get("/sse", headers={"Authorization": "Bearer "})
        assert resp.status_code == 401


async def test_sse_rejects_empty_bearer_and_non_sse_passes_through() -> None:
    # A request with no Authorization header at all, on a non-/sse path,
    # must NOT get the 401 (middleware only guards /sse).
    app = server_mod.create_app()
    transport = httpx.ASGITransport(app=cast(Any, app))
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        resp = await client.get("/")
        assert resp.status_code != 401


# ---- F8: bounded token cache + managed client lifecycle ----


async def test_token_cache_evicts_expired_entries_on_access(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """An expired entry must not linger — validating any token sweeps it."""
    server_mod._TOKEN_CACHE.clear()
    server_mod._TOKEN_CACHE["stale-token"] = ("user-stale", time.monotonic() - 901.0)
    server_mod._TOKEN_CACHE["fresh-token"] = ("user-fresh", time.monotonic())

    async def fake_validate(token: str, base_url: str) -> dict[str, object]:
        return {"userId": "user-new"}

    monkeypatch.setattr(server_mod, "validate_token", fake_validate)
    try:
        assert await server_mod._validate_cached("new-token") == "user-new"
        assert "stale-token" not in server_mod._TOKEN_CACHE
        assert "fresh-token" in server_mod._TOKEN_CACHE
        assert server_mod._TOKEN_CACHE["new-token"][0] == "user-new"
    finally:
        server_mod._TOKEN_CACHE.clear()


async def test_token_cache_evicts_oldest_when_full(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """The cache is bounded — a new entry past the cap evicts the oldest."""
    server_mod._TOKEN_CACHE.clear()
    now = time.monotonic()
    for i in range(server_mod.TOKEN_CACHE_MAX_ENTRIES):
        server_mod._TOKEN_CACHE[f"token-{i}"] = (f"user-{i}", now)

    async def fake_validate(token: str, base_url: str) -> dict[str, object]:
        return {"userId": "user-new"}

    monkeypatch.setattr(server_mod, "validate_token", fake_validate)
    try:
        assert await server_mod._validate_cached("new-token") == "user-new"
        assert len(server_mod._TOKEN_CACHE) == server_mod.TOKEN_CACHE_MAX_ENTRIES
        assert "token-0" not in server_mod._TOKEN_CACHE  # oldest evicted
        assert "new-token" in server_mod._TOKEN_CACHE
    finally:
        server_mod._TOKEN_CACHE.clear()


async def test_tool_context_closes_clients_on_exit(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Every tool invocation closes its Java and Ollama clients."""
    closed: list[str] = []

    class FakeClient:
        def __init__(self, name: str) -> None:
            self._name = name

        async def aclose(self) -> None:
            closed.append(self._name)

    monkeypatch.setattr(server_mod, "JavaClient", lambda *a, **k: FakeClient("java"))
    monkeypatch.setattr(server_mod, "OllamaClient", lambda *a, **k: FakeClient("llm"))
    reset_token = server_mod._token_var.set("tok")
    reset_user = server_mod._user_var.set("user-1")
    try:
        async with server_mod.tool_context() as ctx:
            assert ctx.user_id == "user-1"
        assert closed == ["java", "llm"]
    finally:
        server_mod._token_var.reset(reset_token)
        server_mod._user_var.reset(reset_user)


async def test_tool_context_closes_clients_on_error(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Clients are closed even when the tool itself raises."""
    closed: list[str] = []

    class FakeClient:
        def __init__(self, name: str) -> None:
            self._name = name

        async def aclose(self) -> None:
            closed.append(self._name)

    monkeypatch.setattr(server_mod, "JavaClient", lambda *a, **k: FakeClient("java"))
    monkeypatch.setattr(server_mod, "OllamaClient", lambda *a, **k: FakeClient("llm"))
    reset_token = server_mod._token_var.set("tok")
    reset_user = server_mod._user_var.set("user-1")
    try:
        with pytest.raises(RuntimeError, match="boom"):
            async with server_mod.tool_context():
                raise RuntimeError("boom")
        assert closed == ["java", "llm"]
    finally:
        server_mod._token_var.reset(reset_token)
        server_mod._user_var.reset(reset_user)
