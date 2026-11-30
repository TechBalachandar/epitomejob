"""The ``interview`` specialist: lists real mock-interview questions for
the user's jobs. It does NOT run a live interview in chat (the AI
interviewer is a follow-up).
"""

from __future__ import annotations

import logging

from app.graph.state import CoachState

from .common import SpecialistContext, _message, _rag_citations, _used

logger = logging.getLogger(__name__)


async def interview_specialist(state: CoachState, ctx: SpecialistContext) -> CoachState:
    """Lists real mock-interview questions for the user's jobs. It does
    NOT run a live interview in chat (the AI interviewer is a follow-up)."""
    tools = ctx.tools()
    lines = [
        (
            "Here are mock interview questions to practice — answer them out loud, "
            "then run a mock session on the Interview page for rubric-scored feedback:"
        )
    ]
    try:
        questions = await ctx.java.get_interview_questions()
        shown = 0
        for item in questions or []:
            if shown >= 5:
                break
            q = item.get("question") or item.get("text") or ""
            if q:
                shown += 1
                lines.append(f"{shown}. {q}")
        if not shown:
            lines.append("I could not load practice questions just now — open the Interview page to see the full list.")
        sessions = await ctx.java.list_interview_sessions()
        if sessions:
            lines.append(
                f"You already have {len(sessions)} mock session(s) — review them "
                "on the Interview page before your next one."
            )
    except Exception as exc:
        logger.warning("interview specialist degraded: %s", exc)
    return CoachState(
        reply_draft="\n".join(lines),
        citations=await _rag_citations(tools, _message(state)),
        actions=list(state.get("actions") or []),
        specialists_used=_used(state, "interview"),
        next="respond",
    )
