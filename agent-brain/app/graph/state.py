"""LangGraph state (contract §6).

State: ``{messages, userId, token, specialist, citations, actions,
specialistsUsed, next, reply_draft, ollama_down}``. ``next`` is a
specialist name or ``"respond"``. The supervisor itself is never listed
in ``specialistsUsed`` — only specialists are.
"""

from __future__ import annotations

from typing import TypedDict

from app.graph.registry import specialist_names

# Derived from the single specialist registry (registry.py) — do not
# maintain a separate list here.
SPECIALISTS: list[str] = specialist_names()


class Citation(TypedDict):
    docId: str
    chunk: str
    score: float
    source: str


class ChatAction(TypedDict, total=False):
    type: str
    status: str  # "proposed" | "done" | "needs_approval"
    approvalId: str | None
    detail: str


class SectionDraft(TypedDict, total=False):
    specialist: str
    draft: str
    # Typed outcome so synthesis can tell a failed step from a step
    # that simply found nothing: "SUCCESS" | "EMPTY" | "FAILED".
    status: str


class SpecialistError(TypedDict):
    specialist: str
    error_code: str
    message: str


class CoachState(TypedDict, total=False):
    messages: list[dict[str, str]]
    user_id: str
    token: str
    specialist: str
    citations: list[Citation]
    actions: list[ChatAction]
    specialists_used: list[str]
    next: str
    reply_draft: str
    ollama_down: bool
    # Planner (multi-intent): the ordered specialist plan, the index of
    # the next step to run, and each specialist's draft in run order.
    # Single-intent turns have a one-element plan and one section.
    plan: list[str]
    plan_step: int
    section_drafts: list[SectionDraft]
    # Handoff (ChatGPT review): intermediate results shared between
    # specialists in one turn, so later steps act on the SAME jobs and
    # resume the earlier steps found — not a fresh, unfiltered search.
    # job_discovery writes discovered_jobs + selected_job_id; resume
    # writes selected_resume_id; matching writes match_results.
    # A step with no handoff data falls back to its own fetch, so a
    # single-intent turn behaves exactly as before.
    discovered_jobs: list[dict[str, object]]
    selected_job_id: str
    selected_resume_id: str | None
    match_results: list[dict[str, object]]
    # A specialist's own outcome for its step ("SUCCESS" | "EMPTY" |
    # "FAILED"). The supervisor wrapper reads it to type the section
    # draft; a specialist that does not set it defaults to SUCCESS.
    outcome_status: str
    # Structured error records (never shown to the user verbatim; the
    # user sees only the section's draft). Lets monitoring tell a failed
    # step from an empty one.
    specialist_errors: list[SpecialistError]
