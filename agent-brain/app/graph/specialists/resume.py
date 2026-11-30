"""The ``resume`` specialist: reads the resume text + profile and gives
concrete improvement advice with citations from the resume.
"""

from __future__ import annotations

import logging
from typing import cast

from app import coach_tools as mcp_tools  # Phase 5B: was `app.mcp.tools`
from app.coach_tools import ToolContext  # Phase 5B: was `app.mcp.tools`
from app.graph.state import Citation, CoachState

from .common import SpecialistContext, _latest_resume_id, _message, _to_citations, _used

logger = logging.getLogger(__name__)

# Skills the seeded Senior AI Engineer roles ask for, keyed by the
# lower-case form to scan for in the resume text (display name as value).
# Used to ground resume advice in what the resume actually says.
_RESUME_SIGNALS: dict[str, str] = {
    "java": "Java",
    "spring boot": "Spring Boot",
    "kafka": "Kafka",
    "python": "Python",
    "langgraph": "LangGraph",
}
# Senior-role skills whose absence is worth naming explicitly.
_MISSING_FOR_SENIOR: tuple[str, ...] = ("python", "langgraph")


def _resume_signals(preview: str) -> tuple[list[str], list[str]]:
    """Skills present in the resume text vs senior-role skills missing from it."""
    lowered = preview.lower()
    present = [display for key, display in _RESUME_SIGNALS.items() if key in lowered]
    missing = [_RESUME_SIGNALS[key] for key in _MISSING_FOR_SENIOR if key not in lowered]
    return present, missing


async def resume_specialist(state: CoachState, ctx: SpecialistContext) -> CoachState:
    """Reads the resume text + profile; gives concrete improvement advice
    with citations from the resume."""
    tools = ctx.tools()
    citations: list[Citation] = []
    resume_id = await _latest_resume_id(ctx)
    advice_lines: list[str] = []
    if resume_id:
        try:
            parsed = await tools_parse_resume(tools, resume_id)
            preview = str(parsed.get("textPreview", ""))
            if preview:
                present, missing = _resume_signals(preview)
                advice_lines.append(
                    "I read your latest resume "
                    f"({parsed.get('charCount', 0)} characters). "
                    + (
                        f"It shows {', '.join(present)} experience."
                        if present
                        else "It does not name a clear technical stack."
                    )
                )
                if missing:
                    advice_lines.append(
                        "What is missing for senior roles: "
                        + ", ".join(missing)
                        + " — not mentioned in your resume, and the "
                        "Senior AI Engineer roles ask for "
                        + ("it" if len(missing) == 1 else "them")
                        + ". Add a project using "
                        + " and ".join(missing)
                        + " with measured outcomes."
                    )
                advice_lines.append(
                    "Make sure every bullet starts with a strong action verb, "
                    "quantifies impact (%, $, users, time saved), and names the "
                    "technologies used — recruiters scan for those first."
                )
            result = await mcp_tools.ask_docs(tools, _message(state), top_k=5)
            citations = _to_citations(cast("list[dict[str, object]]", result.get("chunks", [])))
        except Exception as exc:
            logger.warning("resume specialist degraded: %s", exc)
            advice_lines.append("I could not read your resume just now — please check it is uploaded and READY.")
    else:
        advice_lines.append(
            "I could not find a READY resume. If you just uploaded one, wait "
            "for processing to finish; otherwise upload one on the Resumes page, "
            "then ask me again and I will review it line by line."
        )
    try:
        profile = await ctx.java.get_profile()
        headline = profile.get("headline")
        if headline:
            advice_lines.append(
                f"Your headline is: “{headline}”. Keep it to one line naming your target role + top stack."
            )
    except Exception as exc:
        logger.warning("get_profile failed in resume specialist: %s", exc)
    draft = " ".join(advice_lines) if advice_lines else "Here is a quick resume review."
    return CoachState(
        reply_draft=draft,
        citations=citations,
        actions=list(state.get("actions") or []),
        specialists_used=_used(state, "resume"),
        # Handoff: later steps (matching, application) use this same
        # READY resume instead of re-selecting one.
        selected_resume_id=resume_id,
        next="respond",
    )


async def tools_parse_resume(tools: ToolContext, resume_id: str) -> dict[str, object]:
    return await mcp_tools.parse_resume(tools, resume_id)
