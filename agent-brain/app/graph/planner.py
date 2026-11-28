"""Planner: decompose one chat turn into an ordered multi-specialist plan.

The supervisor still routes a single intent (keyword fallback wins, LLM
only when no keyword matched). The planner sits after it and asks: did
the user ask for *several* things in this one turn?

Multi-intent needs BOTH:
  1. two or more distinct specialist keywords (the router's fallback
     table, reused — every rule that matches, not just the first), and
  2. an explicit multi-part marker: a connector word (and / then / also /
     plus / after / before) or a semicolon.

That conservatism is deliberate. "How well do I match the Senior AI
Engineer job?" matches both ``match`` and ``job``, but it is ONE
question, not a plan — no connector, so it stays a single matching
turn, exactly as before. "Find Java jobs in Reston and check my fit"
has the connector, so it becomes [job_discovery, matching].

The plan is ordered by dependency, not by mention order:
resume grounds everything; job_discovery finds the jobs; matching
scores them; interview prepares for them; learning is independent;
application goes last because it needs a job (and a resume). A plan
is a *sequence* — specialists run one at a time, in order. They do
not share data between steps in v1 (each re-fetches what it needs);
the respond node combines their drafts into one reply. Sharing
discovered jobs into matching is a v2 enhancement, not this change.

When Ollama is down the planner still works: it is purely
deterministic (regex + the connector rule), so multi-intent turns
degrade the same way single-intent turns do.
"""

from __future__ import annotations

import re

from app.graph.router import _COMPILED

# Dependency order for a plan. A plan is the detected intents sorted
# by this list — never by the order the user mentioned them.
PLAN_ORDER: list[str] = [
    "resume",
    "job_discovery",
    "matching",
    "interview",
    "learning",
    "application",
]

# Section headings the respond node uses when a reply combines several
# specialists. Plain text, matching the specialists' own draft style.
SECTION_LABELS: dict[str, str] = {
    "resume": "Resume review",
    "job_discovery": "Jobs",
    "matching": "Your fit",
    "interview": "Interview prep",
    "learning": "Learning",
    "application": "Application",
}

# Explicit multi-part markers. A comma is deliberately NOT one:
# "Reston, Virginia" is a single location, not two requests.
_CONNECTOR_RE = re.compile(r"\b(and|then|also|plus|after|before)\b|;", re.IGNORECASE)


def _has_multi_part_marker(message: str) -> bool:
    return bool(_CONNECTOR_RE.search(message or ""))


def detect_intents(message: str) -> list[str]:
    """Every specialist whose fallback-table keywords appear in the
    message, in dependency (PLAN_ORDER) order. Empty when none match."""
    found: set[str] = set()
    for pattern, specialist in _COMPILED:
        if pattern.search(message or ""):
            found.add(specialist)
    return [name for name in PLAN_ORDER if name in found]


def build_plan(message: str, routed_single: str) -> list[str]:
    """The ordered specialist plan for one turn.

    Two or more intents AND a multi-part marker -> the multi-intent
    plan. One intent -> that specialist alone. No intent -> the
    supervisor's routed specialist alone (current behaviour).
    """
    intents = detect_intents(message)
    if len(intents) >= 2 and _has_multi_part_marker(message):
        return intents
    if len(intents) == 1:
        return intents
    return [routed_single]
