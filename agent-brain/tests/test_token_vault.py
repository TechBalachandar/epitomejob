"""TokenVault tests with a fake psycopg connection (no Postgres).

F4: the raw user token must never travel in a workflow input — it lives
in the server-side vault under an opaque id. These tests pin the vault's
SQL contract (put/get/delete) and that the workflow input carries only
the opaque vault id.

Gate 1, P1: the token is encrypted at rest (Fernet, key from
TOKEN_VAULT_KEY) and ``get`` enforces the owning user in SQL — a
wrong-user lookup never returns a token.
"""

from datetime import UTC, datetime
from typing import Self, cast

from cryptography.fernet import Fernet

from app.temporal.token_vault import TokenVault

TEST_KEY = Fernet.generate_key().decode()


class FakeVaultCursor:
    def __init__(self, fetchone_result=None, rowcount: int = 0) -> None:
        self.executed: list[tuple[str, tuple[object, ...] | None]] = []
        self._fetchone_result = fetchone_result
        self.rowcount = rowcount

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *args: object) -> None:
        pass

    def execute(self, sql: str, params: tuple[object, ...] | None = None) -> None:
        self.executed.append((" ".join(sql.split()), params))

    def fetchone(self) -> tuple[object, ...] | None:
        return self._fetchone_result


class FakeVaultConnection:
    def __init__(self, fetchone_result=None, rowcount: int = 0) -> None:
        self.cursor_obj = FakeVaultCursor(fetchone_result, rowcount)
        self.committed = False
        self.closed = False

    def cursor(self) -> FakeVaultCursor:
        return self.cursor_obj

    def commit(self) -> None:
        self.committed = True

    def close(self) -> None:
        self.closed = True


def _vault(conn: FakeVaultConnection) -> TokenVault:
    return TokenVault("postgresql://unused", connection_factory=lambda: conn, key=TEST_KEY)


def test_put_returns_opaque_id_and_inserts_encrypted() -> None:
    conn = FakeVaultConnection()
    vault = _vault(conn)
    vault_id = vault.put("user-1", "secret-token")
    # The id is opaque — it must not be (or contain) the raw token.
    assert vault_id and vault_id != "secret-token" and "secret-token" not in vault_id
    assert len(vault_id) >= 32
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("INSERT INTO vault.tokens" in s for s in sqls)
    # The stored value is ciphertext, not the plaintext token — and it
    # decrypts back to the token under the vault key.
    _, params = next((s, p) for s, p in conn.cursor_obj.executed if "INSERT INTO vault.tokens" in s)
    assert params is not None
    stored = str(params[2])
    assert stored != "secret-token" and "secret-token" not in stored
    assert Fernet(TEST_KEY.encode()).decrypt(stored.encode()).decode() == "secret-token"
    assert conn.committed is True
    assert conn.closed is True


def test_put_purges_expired_rows() -> None:
    conn = FakeVaultConnection(rowcount=2)
    vault = _vault(conn)
    vault.put("user-1", "secret-token")
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("DELETE FROM vault.tokens WHERE expires_at <= NOW()" in s for s in sqls)


def test_get_returns_token_when_present_and_user_matches() -> None:
    stored = Fernet(TEST_KEY.encode()).encrypt(b"secret-token").decode()
    conn = FakeVaultConnection(fetchone_result=(stored,))
    vault = _vault(conn)
    assert vault.get("vault-1", "user-1") == "secret-token"
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("SELECT token FROM vault.tokens" in s for s in sqls)
    assert any("expires_at > NOW()" in s for s in sqls)
    # The owning user is enforced in the SQL, not just by the caller.
    _, params = next((s, p) for s, p in conn.cursor_obj.executed if "SELECT token FROM vault.tokens" in s)
    assert params == ("vault-1", "user-1")
    assert any("user_id = %s" in s for s in sqls)


def test_get_returns_none_when_missing_or_expired() -> None:
    conn = FakeVaultConnection(fetchone_result=None)
    vault = _vault(conn)
    assert vault.get("vault-gone", "user-1") is None


def test_get_returns_none_for_legacy_plaintext_row() -> None:
    """A row written before encryption (plaintext in the column) fails
    to decrypt and is treated as missing — never returned as-is."""
    conn = FakeVaultConnection(fetchone_result=("secret-token",))
    vault = _vault(conn)
    assert vault.get("vault-1", "user-1") is None


def test_delete_issues_delete() -> None:
    conn = FakeVaultConnection()
    vault = _vault(conn)
    vault.delete("vault-1")
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("DELETE FROM vault.tokens WHERE vault_id" in s for s in sqls)
    assert conn.committed is True


def test_no_key_refuses_to_construct() -> None:
    """Never silent: with no TOKEN_VAULT_KEY the vault refuses to exist
    rather than store plaintext — and no DB operation is even attempted."""
    import pytest

    calls: list[None] = []

    def _never_called() -> FakeVaultConnection:
        calls.append(None)
        raise AssertionError("connection factory must not be called without a key")

    with pytest.raises(RuntimeError, match="TOKEN_VAULT_KEY"):
        TokenVault("postgresql://unused", connection_factory=_never_called)
    assert calls == []


def test_validate_vault_key_fails_without_key(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """Startup validation fails loudly when no key is configured."""
    import pytest

    import app.config as config_mod
    from app.temporal.token_vault import validate_vault_key

    monkeypatch.setattr(config_mod.settings, "token_vault_key", None)
    with pytest.raises(RuntimeError, match="TOKEN_VAULT_KEY"):
        validate_vault_key()


def test_validate_vault_key_rejects_invalid_key(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    import pytest

    import app.config as config_mod
    from app.temporal.token_vault import validate_vault_key

    monkeypatch.setattr(config_mod.settings, "token_vault_key", "not-a-fernet-key")
    with pytest.raises(ValueError, match="not a valid Fernet key"):
        validate_vault_key()


def test_get_vault_fails_without_key(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """The process-local singleton also fails closed with no key."""
    import pytest

    import app.config as config_mod
    import app.temporal.token_vault as vault_mod

    monkeypatch.setattr(config_mod.settings, "token_vault_key", None)
    monkeypatch.setattr(vault_mod, "_vault", None)
    with pytest.raises(RuntimeError, match="TOKEN_VAULT_KEY"):
        vault_mod.get_vault()


def test_invalid_key_is_rejected() -> None:
    import pytest

    with pytest.raises(ValueError, match="not a valid Fernet key"):
        TokenVault(
            "postgresql://unused",
            connection_factory=lambda: FakeVaultConnection(),
            key="not-a-fernet-key",
        )


def test_workflow_input_carries_vault_id_not_token() -> None:
    """F4 regression: CoachChatInput must not have a token field at all —
    the raw token can never reach Temporal history through the input."""
    import dataclasses

    from app.temporal.workflows import CoachChatInput

    fields = {f.name for f in dataclasses.fields(CoachChatInput)}
    assert fields == {"message", "user_id", "vault_id"}
    assert "token" not in fields


# --- End-to-end behaviour against an in-memory fake DB -------------------
# The fake below honours the same contract the SQL expresses: the SELECT
# only matches the owning user and only while unexpired, and the purge
# only removes expired rows. It lets the tests prove wrong-user and
# expiry behaviour through the real put()/get() code paths.


class _MemoryCursor:
    def __init__(self, db: "_MemoryDB") -> None:
        self._db = db
        self.executed: list[tuple[str, tuple[object, ...] | None]] = []
        self.rowcount = 0
        self._result: tuple[object, ...] | None = None

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *args: object) -> None:
        pass

    def execute(self, sql: str, params: tuple[object, ...] | None = None) -> None:
        norm = " ".join(sql.split())
        self.executed.append((norm, params))
        now = datetime.now(UTC)
        if norm.startswith("DELETE FROM vault.tokens WHERE expires_at <= NOW()"):
            before = len(self._db.rows)
            self._db.rows = {k: v for k, v in self._db.rows.items() if cast(datetime, v["expires_at"]) > now}
            self.rowcount = before - len(self._db.rows)
        elif norm.startswith("INSERT INTO vault.tokens"):
            assert params is not None
            vault_id, user_id, token, expires_at = params
            self._db.rows[str(vault_id)] = {
                "user_id": user_id,
                "token": token,
                "expires_at": expires_at,
            }
            self.rowcount = 1
        elif norm.startswith("SELECT token FROM vault.tokens"):
            assert params is not None
            vault_id, user_id = params
            row = self._db.rows.get(str(vault_id))
            if row is not None and row["user_id"] == user_id and cast(datetime, row["expires_at"]) > now:
                self._result = (row["token"],)
            else:
                self._result = None
        elif norm.startswith("DELETE FROM vault.tokens WHERE vault_id"):
            assert params is not None
            self._db.rows.pop(str(params[0]), None)
            self.rowcount = 1

    def fetchone(self) -> tuple[object, ...] | None:
        return self._result


class _MemoryDB:
    def __init__(self) -> None:
        self.rows: dict[str, dict[str, object]] = {}
        self.cursor_obj = _MemoryCursor(self)
        self.committed = False
        self.closed = False

    def cursor(self) -> _MemoryCursor:
        return self.cursor_obj

    def commit(self) -> None:
        self.committed = True

    def close(self) -> None:
        self.closed = True


def _memory_vault(db: _MemoryDB) -> TokenVault:
    return TokenVault("postgresql://unused", connection_factory=lambda: db, key=TEST_KEY)


def test_roundtrip_stores_ciphertext_not_plaintext() -> None:
    db = _MemoryDB()
    vault = _memory_vault(db)
    vault_id = vault.put("user-1", "secret-token")
    assert len(db.rows) == 1
    stored = str(db.rows[vault_id]["token"])
    assert stored != "secret-token" and "secret-token" not in stored
    assert vault.get(vault_id, "user-1") == "secret-token"


def test_wrong_user_cannot_retrieve() -> None:
    db = _MemoryDB()
    vault = _memory_vault(db)
    vault_id = vault.put("user-1", "secret-token")
    # Another user gets nothing — and the owner's entry is untouched.
    assert vault.get(vault_id, "user-2") is None
    assert vault.get(vault_id, "user-1") == "secret-token"


def test_expired_token_returns_none() -> None:
    db = _MemoryDB()
    vault = _memory_vault(db)
    vault_id = vault.put("user-1", "secret-token", ttl_seconds=-60)
    assert vault.get(vault_id, "user-1") is None


def test_expired_rows_are_purged_on_next_put() -> None:
    db = _MemoryDB()
    vault = _memory_vault(db)
    stale_id = vault.put("user-1", "old-token", ttl_seconds=-60)
    assert stale_id in db.rows
    vault.put("user-1", "new-token")
    assert stale_id not in db.rows
