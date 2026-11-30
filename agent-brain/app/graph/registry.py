"""Single specialist registry (ChatGPT review: one source of truth).

Before this, a specialist's name, keywords, plan order, dependencies
and display label lived in four places — ``SPECIALISTS`` (state.py),
``PLAN_ORDER`` (planner.py), ``FALLBACK_RULES`` (router.py) and
``SPECIALIST_NODES`` (``specialists/__init__.py``) — so adding or renaming one
needed coordinated edits and a partial update left routing, planning
and graph registration inconsistent. Now the *metadata* lives here
exactly once, and the other modules derive from it:

- ``SPECIALISTS`` and the fallback priority order: the dict order.
- ``FALLBACK_RULES``: each spec's ``keyword_pattern``.
- ``PLAN_ORDER`` / plan order: a topological sort of ``depends_on``
  (see planner.topological_plan_order), not a hand-maintained list.
- ``SECTION_LABELS``: each spec's ``label``.

The *implementations* live in the ``specialists`` package — one module per
specialist, with ``SPECIALIST_NODES`` assembled in
``specialists/__init__.py`` — that is where the functions are defined, so
moving them here would create a circular import. The graph builder
validates that the node map's keys match this registry.

Dependency semantics (for planning only, not for single-intent
routing): a specialist's ``depends_on`` names the specialists whose
*output* it consumes when both are in a plan. ``matching`` scores
the jobs ``job_discovery`` found; ``application`` needs a selected
job (from ``job_discovery``) and a resume (from ``resume``). The
other specialists are independent. A plan is topologically sorted
over the *detected* intents only — missing dependencies are NOT
auto-included, so a single-intent turn never grows extra steps; a
step with no handoff data falls back to its own fetch.
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class SpecialistSpec:
    name: str
    # Regex (case-insensitive) detecting this intent in the message.
    # Identical to the contract §6 fallback table.
    keyword_pattern: str
    # Specialists whose output this one consumes when both are planned.
    depends_on: tuple[str, ...] = ()
    # Section heading when a reply combines several specialists.
    label: str = ""


# Dict order = fallback priority order (first match wins for the
# single-intent router). Keep the contract §6 order.
SPECIALIST_SPECS: dict[str, SpecialistSpec] = {
    "resume": SpecialistSpec(
        name="resume",
        keyword_pattern=r"\b(resume|cv)\b",
        depends_on=(),
        label="Resume review",
    ),
    "interview": SpecialistSpec(
        name="interview",
        keyword_pattern=r"\b(interview|mock|practice)\b",
        depends_on=(),
        label="Interview prep",
    ),
    "matching": SpecialistSpec(
        name="matching",
        keyword_pattern=r"\b(match|score|fit|why)\b",
        depends_on=("job_discovery",),
        label="Your fit",
    ),
    "job_discovery": SpecialistSpec(
        name="job_discovery",
        keyword_pattern=r"\b(job|search|find|role|opening)\b",
        depends_on=(),
        label="Jobs",
    ),
    "learning": SpecialistSpec(
        name="learning",
        keyword_pattern=r"\b(learn|courses?|study|skill)\b",
        depends_on=(),
        label="Learning",
    ),
    "application": SpecialistSpec(
        name="application",
        keyword_pattern=r"\b(apply|application|cover)\b",
        depends_on=("job_discovery", "resume"),
        label="Application",
    ),
}


def specialist_names() -> list[str]:
    """Specialist names in fallback-priority order."""
    return list(SPECIALIST_SPECS)


# Canonical workflow order: the order steps run when they have no
# dependency between them. This is the original PLAN_ORDER — a
# workflow (prepare, discover, score, practise, learn, apply), NOT
# the router's fallback priority. The topological sort uses it for
# tie-breaking, so a plan reads as a workflow.
WORKFLOW_ORDER: list[str] = [
    "resume",
    "job_discovery",
    "matching",
    "interview",
    "learning",
    "application",
]


def fallback_rules() -> list[tuple[str, str]]:
    """(keyword_pattern, specialist) pairs, in fallback priority order."""
    return [(spec.keyword_pattern, spec.name) for spec in SPECIALIST_SPECS.values()]


def section_labels() -> dict[str, str]:
    """Specialist name -> section heading."""
    return {spec.name: spec.label for spec in SPECIALIST_SPECS.values()}


def topological_plan_order(intents: list[str]) -> list[str]:
    """Order the detected intents so dependencies run first.

    Kahn's algorithm over the detected intents only. Ties (no
    dependency between two intents) keep the canonical workflow order
    (WORKFLOW_ORDER), so the result reads as a workflow and is
    deterministic. Missing dependencies are NOT added — a plan never
    grows steps the user did not ask for.
    """
    wanted = [name for name in WORKFLOW_ORDER if name in intents]
    wanted_set = set(wanted)
    # Edge: dependency -> dependent, restricted to the detected set.
    remaining_deps: dict[str, set[str]] = {
        name: {d for d in SPECIALIST_SPECS[name].depends_on if d in wanted_set} for name in wanted
    }
    ordered: list[str] = []
    while remaining_deps:
        ready = [name for name in wanted if name in remaining_deps and not remaining_deps[name]]
        if not ready:
            # A dependency cycle among the detected intents (should not
            # happen with the current registry); fall back to registry
            # order for the rest rather than looping forever.
            ordered.extend(name for name in wanted if name in remaining_deps)
            break
        first = ready[0]
        ordered.append(first)
        del remaining_deps[first]
        for deps in remaining_deps.values():
            deps.discard(first)
    return ordered
