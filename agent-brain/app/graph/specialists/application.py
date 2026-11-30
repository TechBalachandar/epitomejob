"""The ``application`` specialist: draft_application / apply_to_job via
the approval gate ONLY.

The agent never applies directly. If the user names no job, it proposes
for the top discovered job and says so explicitly; the user still has
to approve in the inbox before anything happens.
"""

from __future__ import annotations

import logging

from app import coach_tools as mcp_tools  # Phase 5B: was `app.mcp.tools`
from app.graph.state import ChatAction, CoachState

from .common import SpecialistContext, _latest_resume_id, _message, _rag_citations, _used

logger = logging.getLogger(__name__)


async def application_specialist(state: CoachState, ctx: SpecialistContext) -> CoachState:
    """draft_application / apply_to_job via the approval gate ONLY.

    The agent never applies directly. If the user names no job, it proposes
    for the top discovered job and says so explicitly; the user still has
    to approve in the inbox before anything happens.
    """
    tools = ctx.tools()
    message = _message(state).lower()
    actions: list[ChatAction] = list(state.get("actions") or [])
    # Handoff: when an earlier step in this turn already selected a
    # job, apply to THAT job — not a fresh, unfiltered search that
    # could pick a different job than the one the user just saw. When
    # this turn also scored jobs, prefer the best-scored one. A
    # single-intent application turn has no handoff data and falls back
    # to its own search, exactly as before.
    selected_job_id = str(state.get("selected_job_id") or "")
    match_results = list(state.get("match_results") or [])
    if match_results:

        def _score(r: dict[str, object]) -> float:
            s = r.get("score")
            return float(s) if isinstance(s, (int, float)) else -1.0

        best = max(match_results, key=_score)
        best_id = str(best.get("job_id", ""))
        if best_id:
            selected_job_id = best_id
    jobs: list[dict[str, object]] = []
    if not selected_job_id:
        try:
            jobs = await mcp_tools.search_jobs(tools, limit=5)
        except Exception as exc:
            logger.warning("application: search_jobs failed: %s", exc)
    if not selected_job_id and not jobs:
        return CoachState(
            reply_draft="I could not find a job to apply to. Tell me the job title or pick one on the Jobs page first.",
            citations=list(state.get("citations") or []),
            actions=actions,
            specialists_used=_used(state, "application"),
            outcome_status="EMPTY",
            next="respond",
        )
    top = jobs[0] if jobs else {"id": selected_job_id}
    if not jobs and selected_job_id:
        # Handoff path: the job dict lives in the discovered jobs this
        # turn already fetched — look it up by id for the title/company
        # the draft needs, instead of fetching it again.
        discovered = list(state.get("discovered_jobs") or [])
        found = next(
            (j for j in discovered if str(j.get("id", "")) == selected_job_id),
            None,
        )
        if found is not None:
            top = found
    job_id = str(top.get("id", "")) or selected_job_id
    # Handoff: use the resume the resume step selected this turn
    # (or the one matching used); fall back to the latest READY resume.
    resume_id = str(state.get("selected_resume_id") or "") or await _latest_resume_id(ctx)
    try:
        if "apply" in message and "draft" not in message and "cover" not in message:
            result = await mcp_tools.apply_to_job(tools, job_id, resume_id)
            actions.append(
                ChatAction(
                    type="MARK_AS_APPLIED",
                    status="proposed",
                    approvalId=str(result.get("approvalId")),
                    detail=(
                        f"Application to {top.get('title')} at {top.get('company')} proposed — "
                        "approve it in your inbox to mark it as applied in your tracker."
                    ),
                )
            )
            draft = (
                f"I have proposed an application to {top.get('title')} at {top.get('company')}. "
                "Nothing is submitted to the employer — approving it only marks this job as Applied in your tracker. "
                "I never apply without your approval."
            )
        else:
            result = await mcp_tools.draft_application(tools, job_id, resume_id)
            preview = str(result.get("draftPreview", ""))
            actions.append(
                ChatAction(
                    type="DRAFT_APPLICATION",
                    status="proposed",
                    approvalId=str(result.get("approvalId")),
                    detail=(
                        f"Draft application for {top.get('title')} at {top.get('company')} proposed for your review."
                    ),
                )
            )
            draft = (
                f"I drafted an application for {top.get('title')} at {top.get('company')} "
                "and saved it as an approval proposal for your review:\n\n"
                f"{preview}"
                "\n\nApprove it in your inbox to keep it, or reject it to discard it."
            )
    except Exception as exc:
        logger.warning("application specialist: proposal failed: %s", exc)
        actions.append(
            ChatAction(
                type="DRAFT_APPLICATION" if "apply" not in message else "MARK_AS_APPLIED",
                status="needs_approval",
                approvalId=None,
                detail=f"I could not build the approval proposal: {exc}",
            )
        )
        draft = (
            "I wanted to prepare that application, but I could not build the approval proposal. "
            "Please try again, or use the Jobs page."
        )
    return CoachState(
        reply_draft=draft,
        citations=await _rag_citations(tools, _message(state)),
        actions=actions,
        specialists_used=_used(state, "application"),
        # Handoff: record the job this step acted on, so a later step
        # (or a retry) does not re-pick a different job.
        selected_job_id=job_id,
        selected_resume_id=resume_id,
        outcome_status="SUCCESS",
        next="respond",
    )
