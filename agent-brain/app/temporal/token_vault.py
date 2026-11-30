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

Encryption at rest (Gate 1, P1) is MANDATORY — there is no plaintext
mode. The token is encrypted with Fernet (``cryptography``, already
pinned in requirements.txt) before it is written, under a dedicated
application key from ``TOKEN_VAULT_KEY`` (see ``app.config``). The key
is REQUIRED: the vault refuses to construct, and both the API and the
worker refuse to start, when it is absent or invalid — fail closed,
never silently degrade to plaintext. There is no dev-only plaintext
flag and no code path that stores or returns an unencrypted token.
A row read back with the wrong ``user_id`` never returns a token — the
user check is enforced in the SQL itself, not just by the caller. Rows
that fail to decrypt (e.g. written before encryption existed, or
corrupt ciphertext) are treated as missing, never returned.
Postgres backups still contain the vault table, but the tokens in it
are ciphertext — and the 15-minute TTL plus the startup purge
(``app.db_schema``) bound how long a row survives.

Key provisioning: one Fernet key, generated once and shared by the
API and the worker via the ``TOKEN_VAULT_KEY`` env var (compose passes
the same ``.env`` value to both services; see ``.env.example`` and
``agent-brain/README.md``). It is a dedicated vault key — it is NOT
derived from the backend JWT secret (``APP_JWT_SECRET``), which
agent-brain never receives: sharing the signing secret with
agent-brain would let a compromise of this service mint JWTs, and the
compose dev default for that secret is too weak to derive a vault key
from. Generate with::

    python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())"

DDL lives in ``app.db_schema`` and is applied once at startup — this
module performs NO DDL per operation anymore.
"""

from __future__ import annotations

import logging
import secrets
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

import psycopg
from cryptography.fernet import Fernet, InvalidToken

from app.config import settings

logger = logging.getLogger(__name__)

# Matches the access-token lifetime (backend JWT expiration-ms, 15 min).
DEFAULT_TTL_SECONDS = 900


def resolve_vault_key(key: str | bytes | None = None) -> Fernet:
    """Build the vault Fernet from an explicit key or ``TOKEN_VAULT_KEY``.

    Raises ``RuntimeError`` when no key material is configured and
    ``ValueError`` when the configured value is not a valid Fernet key.
    There is no fallback: a missing or invalid key is a hard startup
    error, never a silent downgrade to plaintext storage.
    """
    resolved = settings.token_vault_key if key is None else key
    if not resolved:
        raise RuntimeError(
            "TOKEN_VAULT_KEY is not set; refusing to store tokens "
            "unencrypted. Set TOKEN_VAULT_KEY to a Fernet key "
            '(generate one with `python -c "from cryptography.fernet '
            'import Fernet; print(Fernet.generate_key().decode())"`). '
            "There is no plaintext mode."
        )
    try:
        return Fernet(resolved.encode("utf-8") if isinstance(resolved, str) else resolved)
    except Exception as exc:
        raise ValueError(
            "TOKEN_VAULT_KEY is not a valid Fernet key "
            "(generate one with "
            '`python -c "from cryptography.fernet import Fernet; '
            'print(Fernet.generate_key().decode())"`)'
        ) from exc


def validate_vault_key() -> None:
    """Fail loudly at process startup when the vault key is absent or
    invalid. Called from the API lifespan (``app.main``) and the worker
    entrypoint (``app.temporal.worker``) before any request is served
    or any workflow is polled."""
    resolve_vault_key()


class TokenVault:
    """Sync psycopg access to ``vault.tokens``.

    ``connection_factory`` is injectable for tests (a callable returning a
    connection-like object with ``cursor()`` / ``commit()``). By default it
    opens a real psycopg connection to ``database_url`` per operation.

    ``key`` defaults to ``settings`` (``TOKEN_VAULT_KEY``) and is a
    parameter so tests can pass an ephemeral key without touching env.
    Construction raises ``RuntimeError`` when no key is configured and
    ``ValueError`` when it is invalid — the vault cannot exist without
    encryption.
    """

    def __init__(
        self,
        database_url: str,
        connection_factory: Callable[[], Any] | None = None,
        key: str | None = None,
    ) -> None:
        self.database_url = database_url
        self._connection_factory = connection_factory
        self._fernet: Fernet = resolve_vault_key(key)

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

    def _encrypt(self, token: str) -> str:
        return self._fernet.encrypt(token.encode("utf-8")).decode("utf-8")

    def _decrypt(self, stored: str) -> str | None:
        try:
            return self._fernet.decrypt(stored.encode("utf-8")).decode("utf-8")
        except InvalidToken:
            # Legacy plaintext row (pre-encryption) or corrupt ciphertext:
            # never return it — treat as missing so the caller fails closed.
            logger.warning("token vault entry failed to decrypt; treating as missing")
            return None

    def _purge_expired(self, conn: object) -> int:
        """Delete expired rows; returns (and logs) how many were removed."""
        with conn.cursor() as cur:  # type: ignore[attr-defined]
            cur.execute("DELETE FROM vault.tokens WHERE expires_at <= NOW()")
            deleted = int(getattr(cur, "rowcount", 0) or 0)
        if deleted:
            logger.info("purged %d expired token vault entries", deleted)
        return deleted

    def put(self, user_id: str, token: str, ttl_seconds: int = DEFAULT_TTL_SECONDS) -> str:
        """Store ``token`` (encrypted) under a fresh random opaque id.
        Returns the id. Expired rows are purged first; the count is logged."""
        vault_id = secrets.token_urlsafe(32)
        expires_at = datetime.now(UTC) + timedelta(seconds=ttl_seconds)
        conn = self._connect()
        try:
            self._purge_expired(conn)
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    INSERT INTO vault.tokens (vault_id, user_id, token, expires_at)
                    VALUES (%s, %s, %s, %s)
                    """,
                    (vault_id, user_id, self._encrypt(token), expires_at),
                )
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)
        return vault_id

    def get(self, vault_id: str, expected_user_id: str) -> str | None:
        """Return the token for ``vault_id`` belonging to
        ``expected_user_id``, or None when missing/expired, owned by
        someone else, or undecryptable.

        Does NOT delete on read: the workflow runs two activities and both
        need the token. Expiry (15 min) is the backstop; the final activity
        deletes the entry explicitly after a successful run.
        """
        conn = self._connect()
        try:
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute(
                    """
                    SELECT token FROM vault.tokens
                    WHERE vault_id = %s AND user_id = %s AND expires_at > NOW()
                    """,
                    (vault_id, expected_user_id),
                )
                row = cur.fetchone()
            if row is None:
                return None
            return self._decrypt(str(row[0]))
        finally:
            self._close(conn)

    def delete(self, vault_id: str) -> None:
        """Best-effort removal of one entry (called after the final activity)."""
        conn = self._connect()
        try:
            with conn.cursor() as cur:  # type: ignore[attr-defined]
                cur.execute("DELETE FROM vault.tokens WHERE vault_id = %s", (vault_id,))
            conn.commit()  # type: ignore[attr-defined]
        finally:
            self._close(conn)


def purge_expired_tokens(
    database_url: str,
    connection_factory: Callable[[], Any] | None = None,
) -> int:
    """Standalone expired-row purge for startup maintenance
    (``app.db_schema``). Needs no vault key — it never reads a token."""
    if connection_factory is not None:
        factory = connection_factory
        conn = factory()
    else:
        conn = psycopg.connect(database_url)
    try:
        with conn.cursor() as cur:  # type: ignore[attr-defined]
            cur.execute("DELETE FROM vault.tokens WHERE expires_at <= NOW()")
            deleted = int(getattr(cur, "rowcount", 0) or 0)
        conn.commit()  # type: ignore[attr-defined]
    finally:
        close = getattr(conn, "close", None)
        if callable(close):
            close()
    return deleted


_vault: TokenVault | None = None


def get_vault() -> TokenVault:
    """Process-local singleton (API and worker each have their own; the
    shared state lives in Postgres, not in this process). Raises
    RuntimeError at construction when no key is configured — loud, by
    design (see module docstring)."""
    global _vault
    if _vault is None:
        _vault = TokenVault(settings.database_url)
    return _vault
