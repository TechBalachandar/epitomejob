"""Temporal activities (contract §7).

``run_supervisor_graph`` executes the LangGraph graph in-process inside
the activity. ``index_resume_if_needed`` runs the lazy RAG indexing step.
Activities build their own clients from settings + the caller's token.

F4: the token is NEVER passed through the workflow input — it is looked
up from the server-side token vault (``app.temporal.token_vault``) by
the opaque ``vault_id`` the workflow carries. The final activity
deletes the vault entry after a successful run; expiry (15 min) is the
backstop, and a failed activity deliberately does NOT delete it, so a
retry can still read the token.
"""

from __future__ import annotations

import logging
from typing import Any, cast

from temporalio import activity
from temporalio.exceptions import ApplicationError

from app.config import settings
from app.graph.supervisor import CoachDeps, run_coach
from app.java_client import JavaClient
from app.llm import OllamaClient
from app.rag.index import index_jobs_and_resume
from app.rag.store import RagStore
from app.temporal.token_vault import get_vault

logger = logging.getLogger(__name__)


def _resolve_token(vault_id: str, user_id: str) -> str:
    """Look the caller's token up in the vault. Raises when the entry is
    missing or expired (e.g. the workflow outlived the 15-minute TTL),
    belongs to a different user, or fails to decrypt. That failure is
    permanent — a retry cannot bring the entry back — so it is a
    non-retryable ApplicationError (type TokenVaultExpired, also
    listed in the workflow's retry policy in workflows.py)."""
    token = get_vault().get(vault_id, user_id)
    if not token:
        raise ApplicationError(
            "token vault entry missing or expired",
            type="TokenVaultExpired",
            non_retryable=True,
        )
    return token


def _deps(token: str) -> CoachDeps:
    return CoachDeps(
        java=JavaClient(settings.java_base_url, token),
        llm=OllamaClient(
            base_url=settings.ollama_base_url,
            chat_model=settings.ollama_chat_model,
            embed_model=settings.ollama_embed_model,
            timeout_s=settings.ollama_timeout_s,
        ),
        store=RagStore(settings.database_url),
    )


@activity.defn
async def run_supervisor_graph(input: dict[str, str]) -> dict[str, Any]:
    token = _resolve_token(str(input["vault_id"]), str(input["user_id"]))
    deps = _deps(token)
    try:
        result = await run_coach(str(input["message"]), str(input["user_id"]), token, deps)
    finally:
        await deps.java.aclose()
        await deps.llm.aclose()
    # Success only: delete the vault entry now that the workflow is done.
    # A failure above leaves the entry in place so a retry can still use it.
    try:
        get_vault().delete(str(input["vault_id"]))
    except Exception as exc:
        activity.logger.warning("token vault cleanup failed: %s", exc)
    return result


@activity.defn
async def index_resume_if_needed(input: dict[str, str]) -> dict[str, int]:
    token = _resolve_token(str(input["vault_id"]), str(input["user_id"]))
    deps = _deps(token)
    try:
        # _deps always builds a real RagStore; the cast only narrows the
        # CoachDeps field type (RagStore | None) for the checker.
        return await index_jobs_and_resume(deps.java, cast(RagStore, deps.store), deps.llm)
    except Exception as exc:
        activity.logger.warning("index_resume_if_needed failed: %s", exc)
        return {"jobs": 0, "resume": 0}
    finally:
        await deps.java.aclose()
        await deps.llm.aclose()
