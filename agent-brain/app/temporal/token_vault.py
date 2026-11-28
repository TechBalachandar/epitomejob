"""Short-lived server-side token vault for Temporal workflows (F4).

The Temporal worker runs in a SEPARATE process/container from the
agent-brain API (docker-compose service ``temporal-worker``), so an
in-memory cache in the API process is invisible to the worker. Both
processes share the same Postgres (``DATABASE_URL``), so the vault lives
there: a small table holding ``(vault_id, user_id, token, expires_at)``.

The raw user access token is NEVER put in a workflow input or activity
argument, so it never lands in Temporal workflow history or backups.
The API stores the token under a random opaque vault_id, the workflow
carries only that id, and the worker-side activities look the token up
by id. Entries live at most 15 minutes (the access-token lifetime) and
are deleted after the final activity succeeds; expiry is the backstop.

Residual risk (stated plainly): the token sits in Postgres in the clear
for up to 15 minutes. That is strictly better than Temporal history,
where it persisted indefinitely and in backups — and the vault table is
in the same database that already holds user data. There is no
encryption key configured for this service, so no at-rest encryption is
applied here; if one is introduced, encrypt ``token`` on write.
"""

from __future__ import annotations

import logging
import secrets
from datetime import datetime, timedelta, timezone

import psycopg

from app.config import settings

logger = logging.getLogger(__name__)

# Matches the access-token lifetime (backend JWT expiration-ms, 15 min).
DEFAULT_TTL_SECONDS = 900

_DDL = """
CREATE SCHEMA IF NOT EXISTS vault;
CREATE TABLE IF NOT EXISTS vault.tokens (
    vault_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    token TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_vault_tokens_expires ON vault.tokens (expires_at);
"""


class TokenVault:
    """Sync psycopg access to ``vault.tokens``.

    ``connection_factory`` is injectable for tests (a callable returning a
    connection-like object with ``cursor()`` / ``commit()``). By default it
    opens a real psycopg connection to ``database_url`` per operation.
    """

    def __init__(
        self,
        database_url: str,
        connection_factory: object | None = None,  # callable[[], connection] in practice
    ) -> None:
        self.database_url = database_url
        self._connection_factory = connection_factory

    def _connect(self) -> object:
        if self._connection_factory is not None:
            factory = self._connection_factory  # type: ignore[operator]
            return factory()
        return psycopg.connect(self.database_url)

    @staticmethod
    def _close(conn: object) -> None:
        close = getattr(conn, "close", None)
        if callable(close):
            close()

    def _ensure_table(self, conn: object) -> None:
        with conn.cursor() as cur:  # type: ignore[attr-defined]
            cur.execute(_DDL)

    def _purge_expired(self, conn: object) -> None:
        with conn.cursor() as cur:  # type: ignore[attr-defined]
            cur.execute("DELETE FROM vault.tokens WHERE expires_at <= NOW()")

    def put(self, user_id: str, token: str, ttl_seconds: int = DEFAULT_TTL_SECONDS) -> str:
        """Store ``token`` under a fresh random opaque id. Returns the id."""
        vault_id = secrets.token_urlsafe(32)
        expires_at = datetime.now(timezone.utc) + timedelta(seconds=ttl_seconds)
        conn = self._connect()
        try:
            self._ensure_table(conn)
            self._purge_expired(conn)
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    INSERT INTO vault.tokens (vault_id, user_id, token, expires_at)
                    VALUES (%s, %s, %s, %s)
                    """,
                    (vault_id, user_id, token, expires_at),
                )
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)
        return vault_id

    def get(self, vault_id: str) -> str | None:
        """Return the token for ``vault_id``, or None when missing/expired.

        Does NOT delete on read: the workflow runs two activities and both
        need the token. Expiry (15 min) is the backstop; the final activity
        deletes the entry explicitly after a successful run.
        """
        conn = self._connect()
        try:
            self._ensure_table(conn)
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    SELECT token FROM vault.tokens
                    WHERE vault_id = %s AND expires_at > NOW()
                    """,
                    (vault_id,),
                )
                row = cur.fetchone()
            if row is None:
                return None
            return str(row[0])
        finally:
            self._close(conn)

    def delete(self, vault_id: str) -> None:
        """Best-effort removal of one entry (called after the final activity)."""
        conn = self._connect()
        try:
            self._ensure_table(conn)
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute("DELETE FROM vault.tokens WHERE vault_id = %s", (vault_id,))
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)


_vault: TokenVault | None = None


def get_vault() -> TokenVault:
    """Process-local singleton (API and worker each have their own; the
    shared state lives in Postgres, not in this process)."""
    global _vault
    if _vault is None:
        _vault = TokenVault(settings.database_url)
    return _vault
