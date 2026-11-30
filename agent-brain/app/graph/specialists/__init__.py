"""The six specialist nodes (contract §6).

Each specialist is an async function ``(state, ctx) -> partial state``.
Specialists NEVER write anything except through the coach tools in
``app.coach_tools`` (relocated verbatim from ``app.mcp.tools`` in Phase
5B; the MCP server now lives in the separate mcp-service) — and those
tools never write without proposing a Java approval first. Agents never
approve each other; only the user approves.

``learning`` is a CURATOR ONLY: it returns links from a static curated list
(the same sources as the W0 learning page) matched to the requested topic.
No course library, no generated course content.

Split (Gate 3): one module per specialist under this package, plus
``common.py`` for the helpers shared by two or more specialists. This
``__init__`` re-exports the public names the old single ``specialists.py``
module exposed (the six functions, ``SpecialistContext``,
``FALLBACK_SUFFIX``, ``CURATED_LEARNING``, ``tools_parse_resume``) and
assembles the single ``SPECIALIST_NODES`` map, so existing imports such
as ``from app.graph.specialists import SPECIALIST_NODES, SpecialistContext``
keep working unchanged.
"""

from __future__ import annotations

from .application import application_specialist
from .common import FALLBACK_SUFFIX, SpecialistContext
from .interview import interview_specialist
from .job_discovery import job_discovery_specialist
from .learning import CURATED_LEARNING, learning_specialist
from .matching import matching_specialist
from .resume import resume_specialist, tools_parse_resume

__all__ = [
    "FALLBACK_SUFFIX",
    "CURATED_LEARNING",
    "SPECIALIST_NODES",
    "SpecialistContext",
    "application_specialist",
    "interview_specialist",
    "job_discovery_specialist",
    "learning_specialist",
    "matching_specialist",
    "resume_specialist",
    "tools_parse_resume",
]

SPECIALIST_NODES: dict[str, object] = {
    "resume": resume_specialist,
    "job_discovery": job_discovery_specialist,
    "matching": matching_specialist,
    "interview": interview_specialist,
    "learning": learning_specialist,
    "application": application_specialist,
}
