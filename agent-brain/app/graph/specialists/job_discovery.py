"""The ``job_discovery`` specialist: search_jobs with the user's filters
(query, location, work type, sponsorship); lists jobs with
title/company/location/salary/sponsors flag. The intro names only the
filters actually applied.
"""

from __future__ import annotations

import logging
import re

from app import coach_tools as mcp_tools  # Phase 5B: was `app.mcp.tools`
from app.graph.state import CoachState

from .common import SpecialistContext, _message, _rag_citations, _used

logger = logging.getLogger(__name__)

# Role / technology / seniority words the backend can match on via the
# ``query`` param of GET /jobs. Only words actually present in the user's
# message are passed — never invented filters.
_JOB_KEYWORDS: tuple[str, ...] = (
    "android",
    "ios",
    "python",
    "java",
    "kotlin",
    "spring boot",
    "spring",
    "kafka",
    "langgraph",
    "machine learning",
    "ai",
    "ml",
    "data",
    "backend",
    "back-end",
    "frontend",
    "front-end",
    "full-stack",
    "fullstack",
    "devops",
    "cloud",
    "aws",
    "azure",
    "mobile",
    "web",
    "security",
    "engineer",
    "developer",
    "architect",
    "analyst",
    "scientist",
    "manager",
    "senior",
    "junior",
    "lead",
    "principal",
    "staff",
)

_LOCATION_RE = re.compile(
    r"\b(?:in|near|around)\s+([A-Z][A-Za-z.'-]+(?:\s+[A-Z][A-Za-z.'-]+)*)"
    r"(?:\s*,\s*([A-Z]{2}))?"
)
_CITY_STATE_RE = re.compile(r"\b([A-Z][A-Za-z.'-]+),\s*([A-Z]{2})\b")


def _extract_location(message: str) -> str | None:
    """A place the user named ("in Reston", "near Ashburn", "Reston, VA").

    Returns the city, with the state appended when given as ``ST``.
    A match that is really a technology word ("interested in Java") is
    ignored, so it never becomes a location filter.
    """
    lowered_keywords = {kw.lower() for kw in _JOB_KEYWORDS}
    match = _LOCATION_RE.search(message)
    if match:
        city = match.group(1).strip()
        # Drop a trailing filler word the regex may have swallowed.
        city = re.sub(r"\s+(for|with|and|jobs?|roles?|positions?)$", "", city, flags=re.IGNORECASE).strip()
        if city and city.lower() not in lowered_keywords:
            state = match.group(2)
            return f"{city}, {state}" if state else city
    fallback = _CITY_STATE_RE.search(message)
    if fallback:
        return f"{fallback.group(1)}, {fallback.group(2)}"
    return None


def _extract_job_filters(message: str) -> dict[str, object]:
    """Structured search filters from the user's own words (F9).

    Only filters actually found in the message are returned. The reply
    must never claim results match a location/technology that was not
    passed to the search.
    """
    lowered = message.lower()
    query_terms = [kw for kw in _JOB_KEYWORDS if kw in lowered]
    query = " ".join(query_terms) if query_terms else None
    work_type = None
    if "remote" in lowered:
        work_type = "REMOTE"
    elif "hybrid" in lowered:
        work_type = "HYBRID"
    elif "on-site" in lowered or "onsite" in lowered or "on site" in lowered:
        work_type = "ONSITE"
    sponsors = True if ("h-1b" in lowered or "h1b" in lowered or "visa" in lowered or "sponsor" in lowered) else None
    return {
        "query": query,
        "location": _extract_location(message),
        "work_type": work_type,
        "sponsors_h1b": sponsors,
    }


async def job_discovery_specialist(state: CoachState, ctx: SpecialistContext) -> CoachState:
    """search_jobs with the user's filters (query, location, work type,
    sponsorship); lists jobs with title/company/location/salary/sponsors
    flag. The intro names only the filters actually applied."""
    tools = ctx.tools()
    message = _message(state)
    filters = _extract_job_filters(message)
    jobs: list[dict[str, object]] = []
    try:
        jobs = await mcp_tools.search_jobs(
            tools,
            query=str(filters["query"]) if filters["query"] else None,
            location=str(filters["location"]) if filters["location"] else None,
            work_type=str(filters["work_type"]) if filters["work_type"] else None,
            sponsors_h1b=bool(filters["sponsors_h1b"]) if filters["sponsors_h1b"] else None,
            limit=10,
        )
    except Exception as exc:
        logger.warning("job_discovery degraded: %s", exc)
    if not jobs:
        draft = (
            "I did not find jobs matching that just now. Try broadening the search, "
            "or check the Jobs page for the full seeded list."
        )
    else:
        applied: list[str] = []
        if filters["query"]:
            applied.append(f"keyword: {filters['query']}")
        if filters["location"]:
            applied.append(f"location: {filters['location']}")
        if filters["work_type"]:
            applied.append(
                f"work type: {_WORK_TYPE_LABELS.get(str(filters['work_type']), str(filters['work_type'])).lower()}"
            )
        if filters["sponsors_h1b"]:
            applied.append("sponsors H-1B: yes")
        intro = "Here are the jobs I found" + (f" ({'; '.join(applied)})" if applied else "") + ":"
        lines = [intro]
        for job in jobs[:10]:
            salary = _salary_text(job)
            work_type = _work_type_text(job.get("workType"))
            lines.append(
                f"- {job.get('title')} at {job.get('company')} — {job.get('location')}"
                f"{salary}{work_type} — sponsors H-1B: {'yes' if job.get('sponsorsH1b') else 'no'}"
            )
        draft = "\n".join(lines)
    # Handoff: later steps (matching, application) score and apply to
    # THESE jobs — not a fresh, unfiltered search that could pick a
    # different job than the one the user just saw.
    selected_job_id = str(jobs[0].get("id", "")) if jobs else ""
    return CoachState(
        reply_draft=draft,
        citations=await _rag_citations(tools, message),
        actions=list(state.get("actions") or []),
        specialists_used=_used(state, "job_discovery"),
        discovered_jobs=jobs,
        selected_job_id=selected_job_id,
        outcome_status="EMPTY" if not jobs else "SUCCESS",
        next="respond",
    )


def _salary_text(job: dict[str, object]) -> str:
    lo, hi = job.get("salaryMin"), job.get("salaryMax")
    if lo is None and hi is None:
        return ""
    if lo is not None and hi is not None:
        return f" (${lo:,}-${hi:,})"
    val = lo if lo is not None else hi
    return f" (${val:,})"


_WORK_TYPE_LABELS = {"REMOTE": "Remote", "HYBRID": "Hybrid", "ONSITE": "On-site"}


def _work_type_text(work_type: object) -> str:
    """Display segment for a job's workType ('' when unknown)."""
    if not isinstance(work_type, str) or not work_type.strip():
        return ""
    label = _WORK_TYPE_LABELS.get(work_type.strip().upper(), work_type.strip().title())
    return f" — {label}"
