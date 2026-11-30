"""Durable /chat request ledger (Gate 1, P0).

Separates *request idempotency* from *conversation intent*: the
workflow id is ``coach-<userId>-<requestId>`` where ``requestId`` is
client-generated (``POST /chat`` body ``requestId`` or the
``X-Request-Id`` header; the server generates a UUID when absent).
The same request id always maps to the same workflow; a new request
id always starts a new workflow, even for identical message text —
so a repeat question is a fresh execution, and a retried request
replays/resumes the original run instead of duplicating it.

One row per (user, request id) in ``coach.chat_requests`` (DDL lives
in ``app.db_schema``, applied once at startup — never per operation):

* ``status='in_flight'`` — workflow started (or starting) for this id.
* ``status='done'`` + ``result`` — the completed ChatResponse dict;
  a retry returns it without touching Temporal at all.
* ``status='failed'`` — the workflow terminally failed; a retry with
  the same id reclaims the row (back to ``in_flight``) and starts a
  fresh run, which ``ALLOW_DUPLICATE_FAILED_ONLY`` permits.

Retention: rows older than ``chat_request_retention_days`` (default 7)
are purged at startup (``app.db_schema.run_startup_maintenance``).
A request id is only ever replayed within minutes of the first
attempt, so 7 days is generous; a stale row can only cause a replay
of an old response, never a duplicate execution.
"""

from __future__ import annotations

import json
import logging
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any

import psycopg

logger = logging.getLogger(__name__)

STATUS_IN_FLIGHT = "in_flight"
STATUS_DONE = "done"
STATUS_FAILED = "failed"

DEFAULT_RETENTION_DAYS = 7


@dataclass
class ClaimResult:
    """Outcome of ``claim``: whether this call owns a fresh run."""

    is_new: bool
    workflow_id: str
    message_hash: str
    status: str
    result: dict[str, object] | None


class ChatRequestStore:
    """Sync psycopg access to ``coach.chat_requests``.

    ``connection_factory`` is injectable for tests (a callable returning a
    connection-like object with ``cursor()`` / ``commit()``). By default it
    opens a real psycopg connection to ``database_url`` per operation.
    """

    def __init__(
        self,
        database_url: str,
        connection_factory: Callable[[], Any] | None = None,
    ) -> None:
        self.database_url = database_url
        self._connection_factory = connection_factory

    def _connect(self) -> object:
        if self._connection_factory is not None:
            factory = self._connection_factory
            return factory()
        return psycopg.connect(self.database_url)

    @staticmethod
    def _close(conn: object) -> None:
        close = getattr(conn, "close", None)
        if callable(close):
            close()

    def claim(self, user_id: str, request_id: str, workflow_id: str, message_hash: str) -> ClaimResult:
        """Atomically claim ``request_id`` for this user.

        Returns ``is_new=True`` when this call owns a fresh run. When the
        id was already claimed, returns the existing row (``is_new=False``)
        so the caller can replay a ``done`` result or resume an
        ``in_flight`` workflow. A ``failed`` row is reclaimed as new.
        Raises when the row exists but vanished between the two queries
        (concurrent delete — only the retention purge deletes rows).
        """
        conn = self._connect()
        try:
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    INSERT INTO coach.chat_requests
                        (user_id, request_id, workflow_id, message_hash, status)
                    VALUES (%s, %s, %s, %s, 'in_flight')
                    ON CONFLICT (user_id, request_id) DO NOTHING
                    RETURNING workflow_id, message_hash, status, result
                    """,
                    (user_id, request_id, workflow_id, message_hash),
                )
                row = cur.fetchone()
                if row is not None:
                    conn.commit()  # type: ignore[attr-defined]
                    return ClaimResult(
                        is_new=True,
                        workflow_id=str(row[0]),
                        message_hash=str(row[1]),
                        status=str(row[2]),
                        result=_as_result_dict(row[3]),
                    )
                cur.execute(
                    """
                    SELECT workflow_id, message_hash, status, result
                    FROM coach.chat_requests
                    WHERE user_id = %s AND request_id = %s
                    """,
                    (user_id, request_id),
                )
                existing = cur.fetchone()
            if existing is None:
                raise RuntimeError(f"chat request {user_id}/{request_id} vanished after claim conflict")
            workflow_id_existing = str(existing[0])
            message_hash_existing = str(existing[1])
            status_existing = str(existing[2])
            result_existing = _as_result_dict(existing[3])
            if status_existing == STATUS_FAILED:
                # The previous run terminally failed: reclaim the row so a
                # retry with the same id starts a fresh run.
                with conn.cursor() as cur:  # type: ignore[attr-defined]
                    cur.execute(
                        """
                        UPDATE coach.chat_requests
                        SET status = 'in_flight', updated_at = NOW()
                        WHERE user_id = %s AND request_id = %s
                        """,
                        (user_id, request_id),
                    )
                conn.commit()  # type: ignore[attr-defined]
                return ClaimResult(
                    is_new=True,
                    workflow_id=workflow_id_existing,
                    message_hash=message_hash_existing,
                    status=STATUS_IN_FLIGHT,
                    result=None,
                )
            return ClaimResult(
                is_new=False,
                workflow_id=workflow_id_existing,
                message_hash=message_hash_existing,
                status=status_existing,
                result=result_existing,
            )
        finally:
            self._close(conn)

    def complete(self, user_id: str, request_id: str, result: dict[str, object]) -> None:
        """Persist the finished ChatResponse dict for ``request_id``."""
        conn = self._connect()
        try:
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    UPDATE coach.chat_requests
                    SET status = 'done', result = %s::jsonb, updated_at = NOW()
                    WHERE user_id = %s AND request_id = %s
                    """,
                    (json.dumps(result), user_id, request_id),
                )
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)

    def mark_failed(self, user_id: str, request_id: str) -> None:
        """Mark an ``in_flight`` row failed (workflow terminally failed).

        The ``status = 'in_flight'`` guard never clobbers a ``done`` row
        that a concurrent completion just wrote.
        """
        conn = self._connect()
        try:
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    UPDATE coach.chat_requests
                    SET status = 'failed', updated_at = NOW()
                    WHERE user_id = %s AND request_id = %s
                      AND status = 'in_flight'
                    """,
                    (user_id, request_id),
                )
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)

    def purge_old(self, retention_days: int = DEFAULT_RETENTION_DAYS) -> int:
        """Delete rows older than ``retention_days``. Returns the count
        deleted (logged by the startup-maintenance caller)."""
        cutoff = datetime.now(UTC) - timedelta(days=retention_days)
        conn = self._connect()
        try:
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    "DELETE FROM coach.chat_requests WHERE created_at < %s",
                    (cutoff,),
                )
                deleted = int(getattr(cur, "rowcount", 0) or 0)
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)
        if deleted:
            logger.info("purged %d chat request rows older than %d days", deleted, retention_days)
        return deleted


def _as_result_dict(value: object) -> dict[str, object] | None:
    if value is None:
        return None
    if isinstance(value, dict):
        return value  # type: ignore[return-value]
    if isinstance(value, str):
        parsed = json.loads(value)
        return parsed if isinstance(parsed, dict) else None
    return None
