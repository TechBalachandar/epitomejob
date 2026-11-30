"""FastAPI shape tests with mocked Java / Ollama / Temporal / DB.

No network, no Ollama, no Temporal, no Postgres.
"""

from fastapi.testclient import TestClient

import app.main as main_mod
from app.auth import InvalidTokenError
from app.main import app
from tests.fakes import USER_ID, FakeOllama

AUTH = {"Authorization": "Bearer test-token"}


def _client() -> TestClient:
    return TestClient(app, raise_server_exceptions=False)


async def _fake_validate(token: str, java_base_url: str, client=None):  # type: ignore[no-untyped-def]
    return {"userId": USER_ID, "headline": "Java Developer"}


async def _fake_validate_bad(token: str, java_base_url: str, client=None):  # type: ignore[no-untyped-def]
    raise InvalidTokenError("bad token")


def test_health_never_500s_when_deps_down(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "get_llm", lambda: FakeOllama(down=True))

    async def _down() -> bool:
        return False

    monkeypatch.setattr(main_mod, "_temporal_is_up", _down)
    resp = _client().get("/health")
    assert resp.status_code == 200
    assert resp.json() == {"status": "ok", "ollama": "down", "temporal": "down"}


def test_chat_requires_bearer(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    resp = _client().post("/chat", json={"message": "hi", "userId": USER_ID})
    assert resp.status_code == 401


def test_chat_rejects_bad_token(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate_bad)
    resp = _client().post("/chat", json={"message": "hi", "userId": USER_ID}, headers=AUTH)
    assert resp.status_code == 401


def test_chat_rejects_empty_message(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    resp = _client().post("/chat", json={"message": "  ", "userId": USER_ID}, headers=AUTH)
    assert resp.status_code == 400


def test_chat_rejects_userid_mismatch(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    resp = _client().post("/chat", json={"message": "hi", "userId": "someone-else"}, headers=AUTH)
    assert resp.status_code == 401


def test_chat_returns_contract_shape_in_process(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)

    async def _no_temporal(message, user_id, token, request_id=None):  # type: ignore[no-untyped-def]
        return None

    async def _fake_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        return {
            "reply": "hello",
            "citations": [],
            "actions": [],
            "specialistsUsed": ["matching"],
        }

    monkeypatch.setattr(main_mod, "_run_via_temporal", _no_temporal)
    monkeypatch.setattr(main_mod, "run_coach", _fake_run)
    resp = _client().post("/chat", json={"message": "hi", "userId": USER_ID}, headers=AUTH)
    assert resp.status_code == 200
    body = resp.json()
    assert set(body) == {"reply", "citations", "actions", "specialistsUsed"}
    assert body["reply"] == "hello"
    assert body["specialistsUsed"] == ["matching"]


def test_rag_index_rejects_oversize_text(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    resp = _client().post(
        "/rag/index",
        json={"docId": "job:x", "ownerType": "job", "ownerId": "x", "text": "a" * 200_001},
        headers=AUTH,
    )
    assert resp.status_code == 400


def test_chat_returns_pending_when_temporal_times_out(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """F5: a Temporal timeout must NOT fall back to a second in-process run.
    The response carries the pending workflow id instead, and run_coach
    is never invoked."""
    from app.main import TemporalOutcome

    async def _pending(message, user_id, token, request_id=None):  # type: ignore[no-untyped-def]
        return TemporalOutcome(status="pending", workflow_id="coach-abc")

    async def _must_not_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        raise AssertionError("in-process fallback must not run on timeout")

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "_run_via_temporal", _pending)
    monkeypatch.setattr(main_mod, "run_coach", _must_not_run)
    resp = _client().post("/chat", json={"message": "hi", "userId": USER_ID}, headers=AUTH)
    assert resp.status_code == 200
    body = resp.json()
    assert body["pendingWorkflowId"] == "coach-abc"
    assert "still working" in body["reply"]


def test_rag_index_rejects_unknown_job(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """F7: indexing a job that does not exist in the backend is a 404 —
    shared job documents cannot be overwritten with an invented id."""
    from app.java_client import JavaClientError

    class _FakeJavaClient:
        def __init__(self, *args, **kwargs):  # type: ignore[no-untyped-def]
            pass

        async def get_job(self, job_id):  # type: ignore[no-untyped-def]
            raise JavaClientError(404, "Java resource not found: /jobs/nope")

        async def list_resumes(self):  # type: ignore[no-untyped-def]
            return []

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "JavaClient", _FakeJavaClient)
    resp = _client().post(
        "/rag/index",
        json={"docId": "job:nope", "ownerType": "job", "ownerId": "nope", "text": "some job text"},
        headers=AUTH,
    )
    assert resp.status_code == 404


def test_rag_index_accepts_known_job(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """F7: a job that exists in the backend indexes normally (201)."""
    from tests.fakes import FakeOllama, FakeStore

    class _FakeJavaClient:
        def __init__(self, *args, **kwargs):  # type: ignore[no-untyped-def]
            pass

        async def get_job(self, job_id):  # type: ignore[no-untyped-def]
            return {"id": job_id, "title": "Senior AI Engineer"}

        async def list_resumes(self):  # type: ignore[no-untyped-def]
            return []

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "JavaClient", _FakeJavaClient)
    monkeypatch.setattr(main_mod, "get_llm", lambda: FakeOllama(down=False))
    monkeypatch.setattr(main_mod, "get_store", lambda: FakeStore())
    resp = _client().post(
        "/rag/index",
        json={
            "docId": "job:abc",
            "ownerType": "job",
            "ownerId": "abc",
            "text": "Senior AI Engineer at Acme Health builds agentic AI.",
        },
        headers=AUTH,
    )
    assert resp.status_code == 201
    assert resp.json()["chunks"] >= 1


def test_rag_query_empty_chunks_when_ollama_down(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    class _FakeJavaClient:
        calls: list[str] = []

        def __init__(self, *args, **kwargs):  # type: ignore[no-untyped-def]
            pass

        async def list_resumes(self):  # type: ignore[no-untyped-def]
            _FakeJavaClient.calls.append("list_resumes")
            return []

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "JavaClient", _FakeJavaClient)
    monkeypatch.setattr(main_mod, "get_llm", lambda: FakeOllama(down=True))
    resp = _client().post("/rag/query", json={"query": "java", "topK": 5}, headers=AUTH)
    assert resp.status_code == 200
    assert resp.json() == {"chunks": []}
    assert _FakeJavaClient.calls == ["list_resumes"]


def test_chat_passes_body_request_id_through(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """Gate 1, P0: a client requestId in the body reaches the Temporal
    runner, so the workflow id is keyed on the request, not the text."""
    seen: dict[str, object] = {}

    async def _capture(message, user_id, token, request_id=None):  # type: ignore[no-untyped-def]
        seen["request_id"] = request_id

    async def _fake_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        return {"reply": "hello", "citations": [], "actions": [], "specialistsUsed": []}

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "_run_via_temporal", _capture)
    monkeypatch.setattr(main_mod, "run_coach", _fake_run)
    resp = _client().post(
        "/chat",
        json={"message": "hi", "userId": USER_ID, "requestId": "req-body-1"},
        headers=AUTH,
    )
    assert resp.status_code == 200
    assert seen["request_id"] == "req-body-1"


def test_chat_header_request_id_wins_over_body(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """Gate 1, P0: X-Request-Id (the backend tracing convention) wins
    over the body requestId when both are present."""
    seen: dict[str, object] = {}

    async def _capture(message, user_id, token, request_id=None):  # type: ignore[no-untyped-def]
        seen["request_id"] = request_id

    async def _fake_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        return {"reply": "hello", "citations": [], "actions": [], "specialistsUsed": []}

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "_run_via_temporal", _capture)
    monkeypatch.setattr(main_mod, "run_coach", _fake_run)
    resp = _client().post(
        "/chat",
        json={"message": "hi", "userId": USER_ID, "requestId": "req-body-1"},
        headers={**AUTH, "X-Request-Id": "req-header-1"},
    )
    assert resp.status_code == 200
    assert seen["request_id"] == "req-header-1"


def test_chat_rejects_overlong_request_id(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    resp = _client().post(
        "/chat",
        json={"message": "hi", "userId": USER_ID, "requestId": "x" * 129},
        headers=AUTH,
    )
    assert resp.status_code == 400
