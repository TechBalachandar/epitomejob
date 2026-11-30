"""Temporal workflow (contract §7).

``CoachWorkflow`` takes ``{message, userId, vaultId}`` and returns the
``POST /chat`` response object. Workflow id: ``coach-<userId>-<requestId>``
(Gate 1, P0 — request idempotency, not message identity: a new request id
always starts a new workflow, even for identical text). Task queue
``coach-queue``. Approval-wait-via-signal is NOT in W3: the workflow
completes after proposing an approval.

Retry policy (System Design p.5): both activities share the explicit
``COACH_ACTIVITY_RETRY`` below — 1s initial backoff, doubling to a 30s
cap, max 3 attempts. Two failure types never retry, because a retry
cannot fix them: ``TokenVaultExpired`` (the vault entry is gone — the
workflow outlived the 15-minute token TTL) and ``InvalidTokenError``
(Java rejected the token with 401 — a bad token stays bad). Everything
else (Java 5xx, Ollama down, transient network errors) retries.

Temporal's retry has NO jitter knob — the backoff is deterministic
exponential. The thundering-herd protection for retries lives at the
gateway instead (P5-1: jitter on the Retry filter). Do not go looking
for a jitter option here; there is not one.

F4: the raw user access token is NEVER in the workflow input or any
activity argument — Temporal persists those in workflow history. The
API stores the token in the server-side token vault
(``app.temporal.token_vault``) and the workflow carries only the opaque
``vaultId``; worker-side activities look the token up by id.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import timedelta
from typing import Any

from temporalio import workflow
from temporalio.common import RetryPolicy

with workflow.unsafe.imports_passed_through():
    from app.temporal.activities import index_resume_if_needed, run_supervisor_graph


# Explicit activity retry policy (System Design p.5). Was previously the
# bare RetryPolicy(maximum_attempts=3), which left the backoff at
# Temporal's defaults (1s initial, x2, no stated cap) and retried
# permanent failures three times. The numbers are pinned here, not in
# the workflow body, so tests can assert them without running a workflow.
COACH_ACTIVITY_RETRY = RetryPolicy(
    initial_interval=timedelta(seconds=1),
    backoff_coefficient=2.0,
    maximum_interval=timedelta(seconds=30),
    maximum_attempts=3,
    non_retryable_error_types=["TokenVaultExpired", "InvalidTokenError"],
)


@dataclass
class CoachChatInput:
    message: str
    user_id: str
    # Opaque id into the server-side token vault — NEVER the raw token.
    vault_id: str


@workflow.defn
class CoachWorkflow:
    @workflow.run
    async def run(self, input: CoachChatInput) -> dict[str, Any]:
        await workflow.execute_activity(
            index_resume_if_needed,
            {"user_id": input.user_id, "vault_id": input.vault_id},
            start_to_close_timeout=timedelta(seconds=60),
            retry_policy=COACH_ACTIVITY_RETRY,
        )
        result = await workflow.execute_activity(
            run_supervisor_graph,
            {"message": input.message, "user_id": input.user_id, "vault_id": input.vault_id},
            start_to_close_timeout=timedelta(seconds=120),
            retry_policy=COACH_ACTIVITY_RETRY,
        )
        return result  # type: ignore[no-any-return]
