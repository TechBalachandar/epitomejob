"""TokenVault tests with a fake psycopg connection (no Postgres).

F4: the raw user token must never travel in a workflow input — it lives
in the server-side vault under an opaque id. These tests pin the vault's
SQL contract (put/get/delete) and that the workflow input carries only
the opaque vault id.
"""

from app.temporal.token_vault import TokenVault


class FakeVaultCursor:
    def __init__(self, fetchone_result=None) -> None:
        self.executed: list[tuple[str, tuple[object, ...] | None]] = []
        self._fetchone_result = fetchone_result

    def __enter__(self) -> "FakeVaultCursor":
        return self

    def __exit__(self, *args: object) -> None:
        pass

    def execute(self, sql: str, params: tuple[object, ...] | None = None) -> None:
        self.executed.append((" ".join(sql.split()), params))

    def fetchone(self) -> tuple[object, ...] | None:
        return self._fetchone_result


class FakeVaultConnection:
    def __init__(self, fetchone_result=None) -> None:
        self.cursor_obj = FakeVaultCursor(fetchone_result)
        self.committed = False
        self.closed = False

    def cursor(self) -> FakeVaultCursor:
        return self.cursor_obj

    def commit(self) -> None:
        self.committed = True

    def close(self) -> None:
        self.closed = True


def test_put_returns_opaque_id_and_inserts() -> None:
    conn = FakeVaultConnection()
    vault = TokenVault("postgresql://unused", connection_factory=lambda: conn)
    vault_id = vault.put("user-1", "secret-token")
    # The id is opaque — it must not be (or contain) the raw token.
    assert vault_id and vault_id != "secret-token" and "secret-token" not in vault_id
    assert len(vault_id) >= 32
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("INSERT INTO vault.tokens" in s for s in sqls)
    assert conn.committed is True
    assert conn.closed is True


def test_get_returns_token_when_present() -> None:
    conn = FakeVaultConnection(fetchone_result=("secret-token",))
    vault = TokenVault("postgresql://unused", connection_factory=lambda: conn)
    assert vault.get("vault-1") == "secret-token"
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("SELECT token FROM vault.tokens" in s for s in sqls)
    assert any("expires_at > NOW()" in s for s in sqls)


def test_get_returns_none_when_missing_or_expired() -> None:
    conn = FakeVaultConnection(fetchone_result=None)
    vault = TokenVault("postgresql://unused", connection_factory=lambda: conn)
    assert vault.get("vault-gone") is None


def test_delete_issues_delete() -> None:
    conn = FakeVaultConnection()
    vault = TokenVault("postgresql://unused", connection_factory=lambda: conn)
    vault.delete("vault-1")
    sqls = [s for s, _ in conn.cursor_obj.executed]
    assert any("DELETE FROM vault.tokens WHERE vault_id" in s for s in sqls)
    assert conn.committed is True


def test_workflow_input_carries_vault_id_not_token() -> None:
    """F4 regression: CoachChatInput must not have a token field at all —
    the raw token can never reach Temporal history through the input."""
    import dataclasses

    from app.temporal.workflows import CoachChatInput

    fields = {f.name for f in dataclasses.fields(CoachChatInput)}
    assert fields == {"message", "user_id", "vault_id"}
    assert "token" not in fields
