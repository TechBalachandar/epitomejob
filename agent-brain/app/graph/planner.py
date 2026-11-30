"""Planner: decompose one chat turn into an ordered multi-specialist plan.

The supervisor still routes a single intent (keyword fallback wins, LLM
only when no keyword matched). The planner sits after it and asks: did
the user ask for *several* things in this one turn?

Multi-intent needs ALL of:
  1. two or more distinct specialist keywords (the registry's fallback
     table, reused — every rule that matches, not just the first),
  2. an explicit multi-part marker: a connector word (and / then / also /
     plus / after / before) or a semicolon, and
  3. each intent not negated, and not merely mentioned in passing.

That conservatism is deliberate. "How well do I match the Senior AI
Engineer job?" matches both ``match`` and ``job``, but it is ONE
question, not a plan — no connector, so it stays a single matching
turn, exactly as before. "I don't want to apply, and I need interview
prep" negates ``application``, so the plan is interview only. "I have
a job and want to improve my resume" mentions a job the user already
has — no search verb, so ``job_discovery`` is not counted.

The plan order is dependency-aware, not a fixed global list: each
specialist declares what it consumes (registry.depends_on), and the
plan is topologically sorted over the *detected* intents. Missing
dependencies are NOT auto-included, so a single-intent turn never
grows extra steps; a step with no handoff data falls back to its own
fetch. ``matching`` scores the jobs ``job_discovery`` found;
``application`` uses the selected job and resume — see state.py's
handoff fields.

When Ollama is down the planner still works: it is purely
deterministic (regex + the connector/negation rules), so multi-intent
turns degrade the same way single-intent turns do.
"""

from __future__ import annotations

import re

from app.graph.registry import (
    SPECIALIST_SPECS,
    section_labels,
    topological_plan_order,
)

# Section headings the respond node uses when a reply combines several
# specialists. Derived from the single registry — do not maintain a
# separate copy here.
SECTION_LABELS: dict[str, str] = section_labels()

# Explicit multi-part markers. A comma is deliberately NOT one:
# "Reston, Virginia" is a single location, not two requests.
_CONNECTOR_RE = re.compile(r"\b(and|then|also|plus|after|before)\b|;", re.IGNORECASE)

# Negation words that, appearing in the SAME CLAUSE as an intent
# keyword, cancel that intent ("I don't want to apply", "no interview
# prep"). Clause-scoped, not window-scoped: a negation in an earlier
# clause must not cancel a later, unrelated intent.
_NEGATION_RE = re.compile(
    r"\b(don't|do not|doesn't|does not|didn't|did not|not|never|won't|will not|can't|cannot|no)\b",
    re.IGNORECASE,
)

_CLAUSE_SPLIT_RE = re.compile(r",|;|\b(?:and|but|then|also|plus)\b", re.IGNORECASE)

# "I have a job" is possession, not a search request. The guard only
# applies when no search verb is present (so "I have a job and want
# to find a new one" still counts as a search).
_POSSESSION_RE = re.compile(r"\b(have|has|had|got)\s+(a\s+|an\s+|the\s+)?jobs?\b", re.IGNORECASE)
_SEARCH_VERB_RE = re.compile(r"\b(find|search|look|show|list|get|browse|seek|fetch|pull)\b", re.IGNORECASE)


def _has_multi_part_marker(message: str) -> bool:
    return bool(_CONNECTOR_RE.search(message or ""))


def _clauses(message: str) -> list[tuple[int, int, str]]:
    """Split into clauses on commas, semicolons and connector words,
    keeping each clause's (start, end, text) so a keyword match can be
    located in its own clause."""
    text = message or ""
    parts: list[tuple[int, int, str]] = []
    start = 0
    for m in _CLAUSE_SPLIT_RE.finditer(text):
        parts.append((start, m.start(), text[start : m.start()]))
        start = m.end()
    parts.append((start, len(text), text[start:]))
    return parts


def _is_negated(message: str, pattern: re.Pattern[str]) -> bool:
    """True when a negation word sits in the SAME CLAUSE as any match
    of the intent's keyword pattern. A negation in an earlier clause
    ("I don't want to apply, and I need interview prep") cancels only
    the intent in its own clause."""
    text = message or ""
    clauses = _clauses(text)
    for m in pattern.finditer(text):
        for cstart, cend, ctext in clauses:
            if cstart <= m.start() < cend:
                if _NEGATION_RE.search(ctext):
                    return True
                break
    return False


def _job_is_possession_not_search(message: str) -> bool:
    """True for "I have a job" with no search verb — a mention of a job
    the user already has, not a request to search for one."""
    text = message or ""
    return bool(_POSSESSION_RE.search(text)) and not bool(_SEARCH_VERB_RE.search(text))


def detect_intents(message: str) -> list[str]:
    """Every specialist the message actually asks for, in dependency
    order. Negated intents and merely-mentioned jobs are excluded."""
    text = message or ""
    compiled: dict[str, re.Pattern[str]] = {
        name: re.compile(spec.keyword_pattern, re.IGNORECASE) for name, spec in SPECIALIST_SPECS.items()
    }
    found: set[str] = set()
    for name, pattern in compiled.items():
        if not pattern.search(text):
            continue
        if _is_negated(text, pattern):
            continue
        if name == "job_discovery" and _job_is_possession_not_search(text):
            continue
        found.add(name)
    return topological_plan_order(list(found))


def build_plan(message: str, routed_single: str) -> list[str]:
    """The ordered specialist plan for one turn.

    Two or more intents AND a multi-part marker -> the multi-intent
    plan (dependency-ordered). One intent -> that specialist alone.
    No intent -> the supervisor's routed specialist alone (current
    behaviour).
    """
    intents = detect_intents(message)
    if len(intents) >= 2 and _has_multi_part_marker(message):
        return intents
    if len(intents) == 1:
        return intents
    return [routed_single]
