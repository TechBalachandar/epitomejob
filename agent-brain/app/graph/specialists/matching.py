"""The ``matching`` specialist: match_score for the top jobs; explains
score, reasons, gaps.
"""

from __future__ import annotations

import logging
from typing import cast

from app import coach_tools as mcp_tools  # Phase 5B: was `app.mcp.tools`
from app.graph.state import Citation, CoachState

from .common import SpecialistContext, _message, _to_citations, _used

logger = logging.getLogger(__name__)


def _score_level(score: object) -> str:
    """Plain-language level for a match score (0-1 or 0-100 scale)."""
    try:
        value = float(score)  # type: ignore[arg-type]
    except (TypeError, ValueError):
        return "a match"
    if value > 1:
        value /= 100
    if value >= 0.8:
        return "a strong match"
    if value >= 0.6:
        return "a good match"
    return "a lower match"


async def matching_specialist(state: CoachState, ctx: SpecialistContext) -> CoachState:
    """match_score for the top jobs; explains score, reasons, gaps."""
    tools = ctx.tools()
    lines: list[str] = []
    # Handoff: when an earlier step in this turn already discovered
    # jobs, score THOSE — not a fresh, unfiltered search. A
    # single-intent matching turn has no handoff data and falls back
    # to its own search, exactly as before.
    jobs = list(state.get("discovered_jobs") or [])
    if not jobs:
        try:
            jobs = await mcp_tools.search_jobs(tools, limit=5)
        except Exception as exc:
            logger.warning("matching: search_jobs failed: %s", exc)
            jobs = []
    if not jobs:
        lines.append("I could not load jobs to score just now. Please try again in a moment.")
    match_results: list[dict[str, object]] = []
    for job in jobs:
        job_id = str(job.get("id", ""))
        if not job_id:
            continue
        try:
            match = await mcp_tools.match_score(tools, job_id)
        except Exception as exc:
            logger.warning("matching: match_score %s failed: %s", job_id, exc)
            continue
        score = match.get("score")
        reasons = match.get("reasons") or []
        match_results.append({"job_id": job_id, "score": score, "reasons": reasons})
        gaps = match.get("gaps") or []
        lines.append(
            f"Your match score for {job.get('title')} at {job.get('company')} is {score} — {_score_level(score)}."
        )
        if isinstance(reasons, list) and reasons:
            lines.append("Your profile fits this role because " + "; ".join(str(r) for r in reasons) + ".")
        if isinstance(gaps, list) and gaps:
            lines.append(
                "What keeps your score from being perfect is the gaps in "
                + ", ".join(str(g) for g in gaps)
                + ": these are skills this role asks for that your profile "
                "does not show yet. Closing those gaps is what would lift "
                "your score toward perfect."
            )
        elif isinstance(reasons, list) and reasons:
            lines.append("You have no gaps for this role — your profile covers everything it asks for.")
    draft = "\n".join(lines) if lines else "No matches scored yet."
    citations: list[Citation] = []
    try:
        result = await mcp_tools.ask_docs(tools, _message(state), top_k=5)
        citations = _to_citations(cast("list[dict[str, object]]", result.get("chunks", [])))
    except Exception as exc:
        logger.warning("matching: ask_docs failed: %s", exc)
    return CoachState(
        reply_draft=draft,
        citations=citations,
        actions=list(state.get("actions") or []),
        specialists_used=_used(state, "matching"),
        # Handoff: the scores for exactly the jobs this turn discovered,
        # so a later step (application) can pick the best-scored one.
        match_results=match_results,
        outcome_status="EMPTY" if not match_results else "SUCCESS",
        next="respond",
    )
