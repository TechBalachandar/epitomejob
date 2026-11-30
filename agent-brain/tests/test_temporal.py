"""Temporal retry policy tests (System Design p.5).

Pins the explicit ``COACH_ACTIVITY_RETRY`` policy and the permanent
failure that must never retry (expired token vault entry). A live
workflow run — proving the policy is attached to both activities at
runtime — needs the Temporal test server, which is not available on
this VM; that check belongs on the Mac/CI gate, not here.
"""

from datetime import timedelta

import pytest
from temporalio.exceptions import ApplicationError

from app.temporal import activities
from app.temporal.workflows import COACH_ACTIVITY_RETRY


class FakeVault:
    def __init__(self, token: str | None, owner: str = "user-1") -> None:
        self._token = token
        self._owner = owner

    def get(self, vault_id: str, expected_user_id: str) -> str | None:
        # Mirrors the real vault: a wrong-user lookup returns nothing.
        if expected_user_id != self._owner:
            return None
        return self._token


def test_retry_policy_is_explicit():
    assert COACH_ACTIVITY_RETRY.initial_interval == timedelta(seconds=1)
    assert COACH_ACTIVITY_RETRY.backoff_coefficient == 2.0
    assert COACH_ACTIVITY_RETRY.maximum_interval == timedelta(seconds=30)
    assert COACH_ACTIVITY_RETRY.maximum_attempts == 3


def test_retry_policy_never_retries_permanent_failures():
    non_retryable = list(COACH_ACTIVITY_RETRY.non_retryable_error_types or [])
    assert "TokenVaultExpired" in non_retryable
    assert "InvalidTokenError" in non_retryable


def test_missing_vault_entry_is_non_retryable(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(activities, "get_vault", lambda: FakeVault(None))

    with pytest.raises(ApplicationError) as excinfo:
        activities._resolve_token("vault-missing", "user-1")

    assert excinfo.value.type == "TokenVaultExpired"
    assert excinfo.value.non_retryable is True


def test_present_vault_entry_resolves(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(activities, "get_vault", lambda: FakeVault("tok-123"))

    assert activities._resolve_token("vault-ok", "user-1") == "tok-123"


def test_wrong_user_vault_entry_is_non_retryable(monkeypatch: pytest.MonkeyPatch) -> None:
    """Gate 1, P1: a vault entry owned by another user must not resolve —
    the worker never sees a token it was not given for this user."""
    monkeypatch.setattr(activities, "get_vault", lambda: FakeVault("tok-123"))

    with pytest.raises(ApplicationError) as excinfo:
        activities._resolve_token("vault-ok", "user-2")

    assert excinfo.value.type == "TokenVaultExpired"
    assert excinfo.value.non_retryable is True
