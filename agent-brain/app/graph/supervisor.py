"""LangGraph supervisor: supervisor -> planner -> specialist(s) -> respond (contract §6).

Flow: ``supervisor`` routes (LLM, else the keyword fallback) and sets
``next``; ``planner`` turns that route into an ordered plan — one
specialist for a single intent, several for a multi-intent turn
("find Java jobs in Reston and check my fit" -> job_discovery, then
matching); each specialist runs in turn and the planner advances to
the next step; ``respond`` combines the specialists' drafts (one
section verbatim for a single intent, labelled sections for several).
When Ollama is down the graph still answers from the deterministic
fallback (routing table + tool results + template reply) and the reply
ends with: "Note: the local model was unreachable, so this answer used
rules only."
"""

from __future__ import annotations

import logging
from dataclasses import dataclass

from langgraph.graph import END, START, StateGraph

from app.graph.planner import SECTION_LABELS, build_plan
from app.graph.router import route_fallback, route_message
from app.graph.specialists import FALLBACK_SUFFIX, SPECIALIST_NODES, SpecialistContext
from app.graph.state import SPECIALISTS, ChatAction, Citation, CoachState, SectionDraft
from app.java_client import JavaClient
from app.llm import OllamaClient
from app.rag.index import index_jobs_and_resume
from app.rag.store import RagStore

logger = logging.getLogger(__name__)


@dataclass
class CoachDeps:
    """Everything one chat turn needs. Built per request from the token."""

    java: JavaClient
    llm: OllamaClient
    store: RagStore | None


def _supervisor_node(ctx: SpecialistContext):
    async def supervisor(state: CoachState) -> CoachState:
        message = ""
        messages = state.get("messages") or []
        if messages:
            message = str(messages[-1].get("content", ""))
        specialist = "matching"
        if state.get("ollama_down"):
            specialist = route_fallback(message)
        else:
            # Fallback wins: a keyword match decides; the LLM decides only
            # when no keyword matched.
            specialist = await route_message(message, ctx.llm)
        return CoachState(specialist=specialist, next=specialist)

    return supervisor


def _planner_node(ctx: SpecialistContext):
    """Decide the plan, then advance it one specialist at a time.

    First entry (no plan yet): build the plan from the message and the
    supervisor's route, then point ``next`` at step 0. Later entries
    (after a specialist): advance ``plan_step``; when the plan is done,
    point ``next`` at ``respond``. The supervisor's single route is the
    fallback when the message is not multi-intent.
    """

    async def planner(state: CoachState) -> CoachState:
        plan = list(state.get("plan") or [])
        step = int(state.get("plan_step") or 0)
        if not plan:
            messages = state.get("messages") or []
            message = str(messages[-1].get("content", "")) if messages else ""
            routed = str(state.get("specialist") or "matching")
            plan = build_plan(message, routed)
            step = 0
            return CoachState(plan=plan, plan_step=step, next=plan[0])
        step += 1
        if step < len(plan):
            return CoachState(plan_step=step, next=plan[step])
        return CoachState(plan_step=step, next="respond")

    return planner


def _specialist_node(name: str, ctx: SpecialistContext):
    fn = SPECIALIST_NODES[name]  # type: ignore[assignment]

    async def node(state: CoachState) -> CoachState:
        # A specialist's returned ``citations`` would overwrite the
        # state's accumulated list, so merge them here (deduped) and
        # append this specialist's draft to the section list. The
        # respond node builds the reply from the sections, so a
        # multi-specialist turn keeps every specialist's answer.
        # The handoff fields (discovered jobs, selected job/resume,
        # match results) are carried through the same way, so a later
        # specialist in this turn acts on the same data — not a fresh,
        # unfiltered search.
        before_citations: list[Citation] = list(state.get("citations") or [])
        before_sections: list[SectionDraft] = list(state.get("section_drafts") or [])
        before_errors = list(state.get("specialist_errors") or [])
        failed = False
        try:
            result = await fn(state, ctx)  # type: ignore[no-any-return]
        except Exception as exc:
            logger.warning("specialist %s raised: %s", name, exc)
            failed = True
            result = CoachState(
                reply_draft=(
                    f"I could not finish the {name.replace('_', ' ')} step just now — please try that part again."
                ),
                citations=[],
                actions=list(state.get("actions") or []),
                specialists_used=[*list(state.get("specialists_used") or []), name],
                next="respond",
            )
        merged: list[Citation] = list(before_citations)
        seen: set[tuple[str, str]] = {(c["docId"], c["chunk"]) for c in merged}
        for c in result.get("citations") or []:
            key = (c["docId"], c["chunk"])
            if key not in seen:
                seen.add(key)
                merged.append(c)
        draft = str(result.get("reply_draft") or "")
        # Typed outcome: FAILED when the specialist raised; EMPTY when
        # it found nothing (it sets outcome_status itself); SUCCESS
        # otherwise. The respond node uses it to tell a failed step
        # from a step that simply found nothing.
        status = "FAILED" if failed else str(result.get("outcome_status") or "SUCCESS")
        if status not in ("SUCCESS", "EMPTY", "FAILED"):
            status = "SUCCESS"
        sections = before_sections
        if draft:
            sections = [
                *before_sections,
                SectionDraft(specialist=name, draft=draft, status=status),
            ]
        errors = before_errors
        if failed:
            # Structured record only — the raw exception never reaches
            # the user; the section draft is the user-facing message.
            errors = [
                *before_errors,
                {
                    "specialist": name,
                    "error_code": "SPECIALIST_FAILED",
                    "message": "specialist raised an exception",
                },
            ]
        out: CoachState = CoachState(
            reply_draft=draft,
            citations=merged,
            actions=list(result.get("actions") or state.get("actions") or []),
            specialists_used=list(result.get("specialists_used") or []),
            section_drafts=sections,
            specialist_errors=errors,
            next="respond",
        )
        # Handoff: pass through any intermediate results this step
        # produced, so the next specialist consumes them. A step that
        # produced none leaves the state's existing value untouched.
        discovered = result.get("discovered_jobs")
        if discovered is not None:
            out["discovered_jobs"] = list(discovered)
        selected_job = result.get("selected_job_id")
        if selected_job:
            out["selected_job_id"] = str(selected_job)
        selected_resume = result.get("selected_resume_id")
        if selected_resume is not None:
            out["selected_resume_id"] = selected_resume
        match_results = result.get("match_results")
        if match_results is not None:
            out["match_results"] = list(match_results)
        return out

    return node


def _respond_node(ctx: SpecialistContext):
    async def respond(state: CoachState) -> CoachState:
        # No LLM rewrite here on purpose: three eval rounds proved the
        # rewrite re-renders a good deterministic draft into echo,
        # approval claims, and invented facts on llama3.1:8b, and prompt
        # bans did not hold at temperature 0.8. The specialist drafts
        # are already plain-text answers, so the reply is the draft
        # verbatim — the respond node only adds the offline suffix.
        sections = list(state.get("section_drafts") or [])
        if len(sections) > 1:
            # Multi-specialist turn: combine the sections under short
            # labels so the user can see which part answered which ask.
            # A failed section is marked as not completed, so the reply
            # never implies a step succeeded when it did not; an empty
            # section keeps its own "I did not find ..." wording.
            parts: list[str] = []
            for section in sections:
                name = str(section.get("specialist") or "")
                label = SECTION_LABELS.get(name, name)
                if section.get("status") == "FAILED":
                    label = f"{label} (not completed)"
                parts.append(f"{label}:\n{section.get('draft') or ''}")
            draft = "\n\n".join(parts)
        elif sections:
            draft = sections[0].get("draft") or ""
        else:
            draft = state.get("reply_draft") or "I could not produce an answer for that — please try rephrasing."
        reply = draft
        if state.get("ollama_down") and FALLBACK_SUFFIX not in reply:
            reply = reply.rstrip() + "\n\n" + FALLBACK_SUFFIX
        return CoachState(reply_draft=reply)

    return respond


def build_graph(ctx: SpecialistContext):
    """Build the supervisor graph for one request's context.

    Flow: supervisor (single route) -> planner (multi-intent plan,
    or the single route) -> specialist -> planner (advance) -> ...
    -> respond. Single-intent turns take the one-element plan, so
    they behave exactly as before.
    """
    graph: StateGraph = StateGraph(CoachState)
    graph.add_node("supervisor", _supervisor_node(ctx))
    graph.add_node("planner", _planner_node(ctx))
    for name in SPECIALISTS:
        graph.add_node(name, _specialist_node(name, ctx))
    graph.add_node("respond", _respond_node(ctx))
    graph.add_edge(START, "supervisor")
    graph.add_edge("supervisor", "planner")
    graph.add_conditional_edges(
        "planner", lambda s: s.get("next", "matching"), {**{n: n for n in SPECIALISTS}, "respond": "respond"}
    )
    for name in SPECIALISTS:
        graph.add_edge(name, "planner")
    graph.add_edge("respond", END)
    return graph.compile()


async def run_coach(
    message: str,
    user_id: str,
    token: str,
    deps: CoachDeps,
) -> dict[str, object]:
    """Run one chat turn end to end. Returns the POST /chat response object."""
    ollama_up = await deps.llm.probe()
    ctx = SpecialistContext(java=deps.java, store=deps.store, llm=deps.llm, token=token, user_id=user_id)
    if deps.store is not None:
        try:
            await index_jobs_and_resume(deps.java, deps.store, deps.llm)
        except Exception as exc:
            logger.warning("lazy indexing failed: %s", exc)
    initial: CoachState = CoachState(
        messages=[{"role": "user", "content": message}],
        user_id=user_id,
        token=token,
        specialist="matching",
        citations=[],
        actions=[],
        specialists_used=[],
        next="matching",
        reply_draft="",
        ollama_down=not ollama_up,
        plan=[],
        plan_step=0,
        section_drafts=[],
    )
    graph = build_graph(ctx)
    final = await graph.ainvoke(initial)
    citations: list[Citation] = list(final.get("citations") or [])
    actions: list[ChatAction] = list(final.get("actions") or [])
    return {
        "reply": str(final.get("reply_draft") or ""),
        "citations": [
            {"docId": c["docId"], "chunk": c["chunk"], "score": c["score"], "source": c["source"]} for c in citations
        ],
        "actions": [
            {
                "type": a.get("type", ""),
                "status": a.get("status", "done"),
                "approvalId": a.get("approvalId"),
                "detail": a.get("detail", ""),
            }
            for a in actions
        ],
        "specialistsUsed": list(final.get("specialists_used") or []),
    }
