"""ChatRequestStore tests with a fake psycopg connection (no Postgres).

Gate 1, P0: the durable /chat request ledger. Pins the claim/replay/
reclaim contract and the SQL it runs on.
"""

import json
from typing import Self

from app.temporal.request_store import (
    STATUS_DONE,
    STATUS_FAILED,
    STATUS_IN_FLIGHT,
    ChatRequestStore,
)


class FakeStoreCursor:
    def __init__(self, fetchone_results=None, rowcount: int = 0) -> None:
        self.executed: list[tuple[str, tuple[object, ...] | None]] = []
        self._results = list(fetchone_results or [])
        self.rowcount = rowcount

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *args: object) -> None:
        pass

    def execute(self, sql: str, params: tuple[object, ...] | None = None) -> None:
        self.executed.append((" ".join(sql.split()), params))

    def fetchone(self) -> tuple[object, ...] | None:
        return self._results.pop(0) if self._results else None


class FakeStoreConnection:
    def __init__(self, fetchone_results=None, rowcount: int = 0) -> None:
        self.cursor_obj = FakeStoreCursor(fetchone_results, rowcount)
        self.committed = False
        self.closed = False

    def cursor(self) -> FakeStoreCursor:
        return self.cursor_obj

    def commit(self) -> None:
        self.committed = True

    def close(self) -> None:
        self.closed = True


def _store(conn: FakeStoreConnection) -> ChatRequestStore:
    return ChatRequestStore("postgresql://unused", connection_factory=lambda: conn)


def test_claim_new_request_inserts_and_owns_the_run() -> None:
    conn = FakeStoreConnection(fetchone_results=[("coach-u-req-1", "hash-1", STATUS_IN_FLIGHT, None)])
    claim = _store(conn).claim("u", "req-1", "coach-u-req-1", "hash-1")
    assert claim.is_new is True
    assert claim.workflow_id == "coach-u-req-1"
    assert claim.status == STATUS_IN_FLIGHT
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("INSERT INTO coach.chat_requests" in s for s in sqls)
    assert any("ON CONFLICT (user_id, request_id) DO NOTHING" in s for s in sqls)
    assert conn.committed is True
    assert conn.closed is True


def test_claim_replays_done_request() -> None:
    done_result = {"reply": "already answered", "citations": []}
    conn = FakeStoreConnection(fetchone_results=[None, ("coach-u-req-1", "hash-1", STATUS_DONE, done_result)])
    claim = _store(conn).claim("u", "req-1", "coach-u-req-1", "hash-1")
    assert claim.is_new is False
    assert claim.status == STATUS_DONE
    assert claim.result == done_result
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("SELECT workflow_id, message_hash, status, result" in s for s in sqls)


def test_claim_reclaims_failed_request_as_new() -> None:
    conn = FakeStoreConnection(fetchone_results=[None, ("coach-u-req-1", "hash-1", STATUS_FAILED, None)])
    claim = _store(conn).claim("u", "req-1", "coach-u-req-1", "hash-1")
    assert claim.is_new is True
    assert claim.status == STATUS_IN_FLIGHT
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("SET status = 'in_flight'" in s for s in sqls)


def test_complete_persists_done_result() -> None:
    conn = FakeStoreConnection()
    result = {"reply": "done", "citations": [], "actions": [], "specialistsUsed": []}
    _store(conn).complete("u", "req-1", result)
    sqls_params = [(s, p) for s, p in conn.cursor_obj.executed if "UPDATE coach.chat_requests" in s]
    assert sqls_params
    sql, params = sqls_params[0]
    assert "SET status = 'done'" in sql
    assert params is not None and json.loads(str(params[0])) == result
    assert params[1:] == ("u", "req-1")
    assert conn.committed is True


def test_mark_failed_never_clobbers_done() -> None:
    conn = FakeStoreConnection()
    _store(conn).mark_failed("u", "req-1")
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("SET status = 'failed'" in s for s in sqls)
    assert any("AND status = 'in_flight'" in s for s in sqls)


def test_purge_old_deletes_before_cutoff_and_reports_count() -> None:
    conn = FakeStoreConnection(rowcount=3)
    deleted = _store(conn).purge_old(retention_days=7)
    assert deleted == 3
    sqls_params = [(s, p) for s, p in conn.cursor_obj.executed if "DELETE FROM coach.chat_requests" in s]
    assert sqls_params
    _, params = sqls_params[0]
    assert params is not None and len(params) == 1  # cutoff timestamp
    assert conn.committed is True
