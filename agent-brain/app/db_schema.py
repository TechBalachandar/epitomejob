"""Agent-brain Postgres schema owned by the Python service.

The Java backend owns its tables via Flyway (``backend/src/main/
resources/db/migration/``), but the Python service owns two tables
that Java never touches:

* ``vault.tokens`` — the server-side token vault (``app.temporal.
  token_vault``): short-lived, encrypted user tokens for Temporal
  workflows.
* ``coach.chat_requests`` — the durable /chat request ledger (``app.
  temporal.request_store``): one row per client request id, holding
  the workflow id and the final result so a retried request replays
  the same run instead of starting a duplicate.

There is no Flyway (or any migration runner) on the Python side, so
this module is the migration: ``ensure_schema`` runs the idempotent
``CREATE ... IF NOT EXISTS`` DDL, and it is applied ONCE at process
startup — from the FastAPI lifespan (``app.main``) and from the
Temporal worker entrypoint (``app.temporal.worker``). It is NEVER run
per operation: the old ``_ensure_table``-on-every-call pattern is
gone from both the vault and the request store.

``run_startup_maintenance`` additionally purges expired vault entries
and request rows older than the retention window, and logs how many
rows it removed. Every step is best-effort: if Postgres is down at
boot the service still starts (``/health`` works with deps down) and
the vault/request-store operations fail closed at call time.
"""

from __future__ import annotations

import logging
from collections.abc import Callable
from typing import Any

import psycopg

from app.config import settings
from app.temporal.request_store import ChatRequestStore
from app.temporal.token_vault import purge_expired_tokens

logger = logging.getLogger(__name__)

SCHEMA_SQL = """
CREATE SCHEMA IF NOT EXISTS vault;
CREATE TABLE IF NOT EXISTS vault.tokens (
    vault_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    token TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_vault_tokens_expires ON vault.tokens (expires_at);
CREATE SCHEMA IF NOT EXISTS coach;
CREATE TABLE IF NOT EXISTS coach.chat_requests (
    user_id TEXT NOT NULL,
    request_id TEXT NOT NULL,
    workflow_id TEXT NOT NULL,
    message_hash TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'in_flight',
    result JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, request_id),
    UNIQUE (workflow_id)
);
CREATE INDEX IF NOT EXISTS idx_chat_requests_created ON coach.chat_requests (created_at);
"""


def ensure_schema(
    database_url: str,
    connection_factory: Callable[[], Any] | None = None,
) -> None:
    """Apply ``SCHEMA_SQL`` once. Idempotent; safe to run on every boot."""
    if connection_factory is not None:
        factory = connection_factory
        conn = factory()
    else:
        conn = psycopg.connect(database_url)
    try:
        with conn.cursor() as cur:  # type: ignore[attr-defined]
            cur.execute(SCHEMA_SQL)
        conn.commit()  # type: ignore[attr-defined]
    finally:
        close = getattr(conn, "close", None)
        if callable(close):
            close()


def run_startup_maintenance(database_url: str | None = None) -> None:
    """Ensure the schema, then purge expired/stale rows. Never raises:
    every failure is logged and the service boots anyway."""
    url = database_url or settings.database_url
    try:
        ensure_schema(url)
    except Exception:  # Postgres may be down at boot; log and continue
        logger.warning("agent-brain schema init failed (is Postgres up?)", exc_info=True)
        return
    try:
        purged_tokens = purge_expired_tokens(url)
        if purged_tokens:
            logger.info("startup: purged %d expired token vault entries", purged_tokens)
    except Exception:  # best-effort cleanup
        logger.warning("startup: purging expired vault tokens failed", exc_info=True)
    try:
        purged_requests = ChatRequestStore(url).purge_old(settings.chat_request_retention_days)
        if purged_requests:
            logger.info("startup: purged %d stale chat request rows", purged_requests)
    except Exception:  # best-effort cleanup
        logger.warning("startup: purging stale chat requests failed", exc_info=True)
