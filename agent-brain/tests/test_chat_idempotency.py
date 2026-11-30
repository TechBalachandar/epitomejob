"""Gate 1 regression tests: /chat request idempotency (P0) and the
no-second-execution rule (P0).

Same message, two request ids → two distinct workflows. Same request
id → the same workflow (replay/resume, never a duplicate start).
A failure AFTER Temporal accepts the workflow → pending, never
"unavailable" (which would let /chat run the coach in-process while
the workflow also runs). A failure BEFORE the workflow starts →
"unavailable", so the in-process fallback is safe.

No Temporal server, no Postgres: the Temporal client, the vault and
the request ledger are all fakes.
"""

import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient
from temporalio.client import WorkflowFailureError

import app.main as main_mod
from app.main import _coach_workflow_id, _run_via_temporal, app
from app.temporal.request_store import (
    STATUS_DONE,
    STATUS_FAILED,
    STATUS_IN_FLIGHT,
    ClaimResult,
)
from tests.fakes import USER_ID

AUTH = {"Authorization": "Bearer test-token"}
DONE_RESULT = {"reply": "done", "citations": [], "actions": [], "specialistsUsed": []}


class FakeHandle:
    def __init__(self, result=None, exc=None):  # type: ignore[no-untyped-def]
        self._result = result
        self._exc = exc

    async def result(self):  # type: ignore[no-untyped-def]
        if self._exc is not None:
            raise self._exc
        return self._result


class FakeTemporalClient:
    def __init__(self, handle: FakeHandle) -> None:
        self.handle = handle
        self.started_ids: list[str] = []
        self.get_handle_ids: list[str] = []

    async def start_workflow(self, *args: object, id: str = "", **kwargs: object) -> FakeHandle:
        self.started_ids.append(id)
        return self.handle

    def get_workflow_handle(self, workflow_id: str) -> FakeHandle:
        self.get_handle_ids.append(workflow_id)
        return self.handle


class FakeVault:
    def put(self, user_id: str, token: str, ttl_seconds: int = 900) -> str:
        return "vault-1"


class FakeRequestStore:
    """In-memory stand-in for ChatRequestStore with the same claim
    contract (new / replay / reclaim-failed)."""

    def __init__(self) -> None:
        self.rows: dict[tuple[str, str], dict[str, object]] = {}

    def claim(self, user_id, request_id, workflow_id, message_hash):  # type: ignore[no-untyped-def]
        key = (user_id, request_id)
        row = self.rows.get(key)
        if row is None:
            self.rows[key] = {
                "workflow_id": workflow_id,
                "message_hash": message_hash,
                "status": STATUS_IN_FLIGHT,
                "result": None,
            }
            return ClaimResult(True, workflow_id, message_hash, STATUS_IN_FLIGHT, None)
        if row["status"] == STATUS_FAILED:
            row["status"] = STATUS_IN_FLIGHT
            return ClaimResult(True, str(row["workflow_id"]), str(row["message_hash"]), STATUS_IN_FLIGHT, None)
        return ClaimResult(
            False,
            str(row["workflow_id"]),
            str(row["message_hash"]),
            str(row["status"]),
            row["result"],  # type: ignore[arg-type]
        )

    def complete(self, user_id, request_id, result):  # type: ignore[no-untyped-def]
        self.rows[(user_id, request_id)].update({"status": STATUS_DONE, "result": result})

    def mark_failed(self, user_id, request_id):  # type: ignore[no-untyped-def]
        self.rows[(user_id, request_id)]["status"] = STATUS_FAILED

    def purge_old(self, retention_days: int = 7) -> int:
        return 0


def _patch(monkeypatch, client, store):  # type: ignore[no-untyped-def]
    async def _connect(address):  # type: ignore[no-untyped-def]
        return client

    monkeypatch.setattr("temporalio.client.Client.connect", _connect)
    monkeypatch.setattr("app.temporal.token_vault.get_vault", lambda: FakeVault())
    monkeypatch.setattr(main_mod, "get_request_store", lambda: store)


def test_workflow_id_is_keyed_on_request_id_not_message() -> None:
    assert _coach_workflow_id("u1", "req-abc") == "coach-u1-req-abc"
    assert _coach_workflow_id("u1", "req-abc") != _coach_workflow_id("u1", "req-def")
    # Unsafe characters are hashed away, never leaked into the id.
    wid = _coach_workflow_id("u1", "weird id with spaces/slashes")
    assert " " not in wid and "/" not in wid
    assert wid.startswith("coach-u1-")


async def test_same_message_two_request_ids_starts_two_workflows(monkeypatch) -> None:
    """P0 regression: a repeat question is a fresh execution — the old
    message-hash workflow id returned the stale completed result."""
    client = FakeTemporalClient(FakeHandle(result=dict(DONE_RESULT)))
    store = FakeRequestStore()
    _patch(monkeypatch, client, store)
    o1 = await _run_via_temporal("same question", "user-1", "tok", request_id="req-1")
    o2 = await _run_via_temporal("same question", "user-1", "tok", request_id="req-2")
    assert o1 is not None and o2 is not None
    assert o1.status == "done" and o2.status == "done"
    assert client.started_ids == ["coach-user-1-req-1", "coach-user-1-req-2"]


async def test_same_request_id_replays_stored_result_without_starting(monkeypatch) -> None:
    client = FakeTemporalClient(FakeHandle(result=dict(DONE_RESULT)))
    store = FakeRequestStore()
    _patch(monkeypatch, client, store)
    o1 = await _run_via_temporal("same question", "user-1", "tok", request_id="req-1")
    o2 = await _run_via_temporal("same question", "user-1", "tok", request_id="req-1")
    assert o1 is not None and o2 is not None
    assert o1.status == "done" and o2.status == "done"
    assert o2.result == DONE_RESULT
    assert client.started_ids == ["coach-user-1-req-1"]  # started once, replayed once


async def test_in_flight_request_id_resumes_handle(monkeypatch) -> None:
    """A retry while the workflow is still running resumes its handle
    instead of starting a second workflow."""
    client = FakeTemporalClient(FakeHandle(result=dict(DONE_RESULT)))
    store = FakeRequestStore()
    from app.main import _message_hash

    store.rows[("user-1", "req-1")] = {
        "workflow_id": "coach-user-1-req-1",
        "message_hash": _message_hash("same question"),
        "status": STATUS_IN_FLIGHT,
        "result": None,
    }
    _patch(monkeypatch, client, store)
    outcome = await _run_via_temporal("same question", "user-1", "tok", request_id="req-1")
    assert outcome is not None
    assert outcome.status == "done"
    assert client.started_ids == []  # no new start
    assert client.get_handle_ids == ["coach-user-1-req-1"]


async def test_same_request_id_different_message_is_conflict(monkeypatch) -> None:
    client = FakeTemporalClient(FakeHandle(result=dict(DONE_RESULT)))
    store = FakeRequestStore()
    _patch(monkeypatch, client, store)
    await _run_via_temporal("question one", "user-1", "tok", request_id="req-1")
    with pytest.raises(HTTPException) as excinfo:
        await _run_via_temporal("different question", "user-1", "tok", request_id="req-1")
    assert excinfo.value.status_code == 409


async def test_post_start_result_failure_returns_pending(monkeypatch) -> None:
    """P0 regression: result() raising after start must NEVER become
    'unavailable' — the workflow may still be running, and an
    in-process fallback would execute the coach a second time."""
    client = FakeTemporalClient(FakeHandle(exc=RuntimeError("result RPC broke")))
    store = FakeRequestStore()
    _patch(monkeypatch, client, store)
    outcome = await _run_via_temporal("q", "user-1", "tok", request_id="req-1")
    assert outcome is not None
    assert outcome.status == "pending"
    assert outcome.workflow_id == "coach-user-1-req-1"
    assert client.started_ids == ["coach-user-1-req-1"]


def test_chat_post_start_failure_returns_pending_without_fallback(monkeypatch) -> None:
    """Endpoint-level P0: after start, /chat returns pending and
    run_coach is never invoked (no duplicate approval proposal)."""
    client = FakeTemporalClient(FakeHandle(exc=RuntimeError("result RPC broke")))
    store = FakeRequestStore()
    _patch(monkeypatch, client, store)

    async def _fake_validate(token: str, java_base_url: str, client=None):  # type: ignore[no-untyped-def]
        return {"userId": USER_ID, "headline": "Java Developer"}

    async def _must_not_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        raise AssertionError("in-process fallback must not run after start")

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "run_coach", _must_not_run)
    resp = TestClient(app, raise_server_exceptions=False).post(
        "/chat",
        json={"message": "hi", "userId": USER_ID, "requestId": "req-1"},
        headers=AUTH,
    )
    assert resp.status_code == 200
    body = resp.json()
    assert body["pendingWorkflowId"] == f"coach-{USER_ID}-req-1"
    assert "same request id" in body["reply"]


async def test_pre_start_connect_failure_returns_unavailable(monkeypatch) -> None:
    """Genuine pre-start failure: no workflow exists, so the fallback
    stays safe and the outcome is 'unavailable'."""

    async def _connect_fail(address):  # type: ignore[no-untyped-def]
        raise ConnectionError("temporal down")

    monkeypatch.setattr("temporalio.client.Client.connect", _connect_fail)
    monkeypatch.setattr(main_mod, "get_request_store", lambda: FakeRequestStore())
    outcome = await _run_via_temporal("q", "user-1", "tok", request_id="req-1")
    assert outcome is not None and outcome.status == "unavailable"


async def test_pre_start_vault_failure_returns_unavailable(monkeypatch) -> None:
    """Vault put failing before start is also a pre-start failure."""
    client = FakeTemporalClient(FakeHandle(result=dict(DONE_RESULT)))

    async def _connect(address):  # type: ignore[no-untyped-def]
        return client

    class _BrokenVault:
        def put(self, user_id: str, token: str, ttl_seconds: int = 900) -> str:
            raise RuntimeError("TOKEN_VAULT_KEY is not set")

    monkeypatch.setattr("temporalio.client.Client.connect", _connect)
    monkeypatch.setattr("app.temporal.token_vault.get_vault", lambda: _BrokenVault())
    monkeypatch.setattr(main_mod, "get_request_store", lambda: FakeRequestStore())
    outcome = await _run_via_temporal("q", "user-1", "tok", request_id="req-1")
    assert outcome is not None and outcome.status == "unavailable"
    assert client.started_ids == []


async def test_workflow_failure_marks_failed_and_retry_starts_fresh(monkeypatch) -> None:
    """A terminally failed workflow frees the request id: the row is
    marked failed, the outcome is 'unavailable' (nothing live), and a
    retry with the same id starts a fresh run."""
    failing = FakeHandle(exc=WorkflowFailureError(cause=RuntimeError("workflow boom")))
    client = FakeTemporalClient(failing)
    store = FakeRequestStore()
    _patch(monkeypatch, client, store)
    o1 = await _run_via_temporal("q", "user-1", "tok", request_id="req-1")
    assert o1 is not None
    assert o1.status == "unavailable"
    assert store.rows[("user-1", "req-1")]["status"] == STATUS_FAILED
    client.handle = FakeHandle(result=dict(DONE_RESULT))
    o2 = await _run_via_temporal("q", "user-1", "tok", request_id="req-1")
    assert o2 is not None
    assert o2.status == "done"
    assert client.started_ids == ["coach-user-1-req-1", "coach-user-1-req-1"]
