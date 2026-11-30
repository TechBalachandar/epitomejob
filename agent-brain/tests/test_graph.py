"""End-to-end graph tests with fakes (Ollama down -> deterministic fallback)."""

from typing import cast

from app.graph.specialists import SpecialistContext, job_discovery_specialist
from app.graph.state import Citation, CoachState
from app.graph.supervisor import CoachDeps, run_coach
from app.rag.index import reset_indexed_cache
from tests.fakes import (
    JOB_ID,
    RESUME_ID,
    TOKEN,
    TRACKER_ID,
    USER_ID,
    FakeJava,
    FakeOllama,
    FakeStore,
)


def _spec_ctx(**kwargs) -> SpecialistContext:
    return SpecialistContext(
        java=kwargs.get("java", FakeJava()),
        store=kwargs.get("store", FakeStore()),
        llm=kwargs.get("llm", FakeOllama(down=True)),
        token=TOKEN,
        user_id=USER_ID,
    )


def _deps(down: bool = True) -> CoachDeps:
    return CoachDeps(java=FakeJava(), llm=FakeOllama(down=down), store=FakeStore())  # type: ignore[arg-type]


async def test_chat_fallback_reply_ends_with_rules_only_note() -> None:
    reset_indexed_cache()
    result = await run_coach("Find Java jobs in Reston", USER_ID, TOKEN, _deps())
    reply = cast(str, result["reply"])
    assert reply.endswith("Note: the local model was unreachable, so this answer used rules only.")
    assert result["specialistsUsed"] == ["job_discovery"]
    assert "Senior AI Engineer" in reply


async def test_matching_turn_uses_citations() -> None:
    reset_indexed_cache()
    # Mocked LLM "up" for embeddings (chat silent -> keyword fallback routing).
    result = await run_coach("How well do I match the Senior AI Engineer job?", USER_ID, TOKEN, _deps(down=False))
    citations = cast(list[Citation], result["citations"])
    assert result["specialistsUsed"] == ["matching"]
    assert citations, "matching turn should carry RAG citations"
    assert all(c["score"] > 0 for c in citations)


async def test_application_turn_proposes_approval_only() -> None:
    reset_indexed_cache()
    deps = _deps()
    result = await run_coach("Apply now for me", USER_ID, TOKEN, deps)
    actions = cast(list[dict[str, object]], result["actions"])
    assert result["specialistsUsed"] == ["application"]
    assert len(actions) == 1
    action = actions[0]
    assert action["type"] == "MARK_AS_APPLIED"
    assert action["status"] == "proposed"
    assert action["approvalId"] == "approval-1"
    # The fake Java recorded exactly one write, and it was a proposal.
    # F6: the payload carries trackerId for the approvals-page tracker update.
    fake_java = cast(FakeJava, deps.java)
    assert fake_java.proposals == [
        {"action": "MARK_AS_APPLIED", "payload": {"jobId": JOB_ID, "resumeId": RESUME_ID, "trackerId": TRACKER_ID}}
    ]
    assert all(
        c.startswith("propose_approval") or c in ("list_jobs", "list_resumes", "get_resume_text", "get_tracker")
        for c in fake_java.calls
    )


async def test_application_reply_is_tracker_only_no_submission_promise() -> None:
    """Option A: approval marks the job Applied in the tracker — the
    reply must never promise the application "will go through" to the
    employer."""
    reset_indexed_cache()
    deps = _deps()
    result = await run_coach("Apply now for me", USER_ID, TOKEN, deps)
    reply = cast(str, result["reply"])
    actions = cast(list[dict[str, object]], result["actions"])
    assert result["specialistsUsed"] == ["application"]
    assert "will go through" not in reply
    assert "Nothing is submitted to the employer" in reply
    assert "marks this job as Applied in your tracker" in reply
    assert len(actions) == 1
    assert "mark it as applied in your tracker" in cast(str, actions[0]["detail"])


async def test_job_discovery_passes_extracted_filters() -> None:
    """F9: 'senior Android jobs in Reston, remote, sponsoring H-1B' must
    reach search_jobs as query + location + work type + sponsorship — not
    just the sponsorship flag."""
    java = FakeJava()
    state = CoachState(
        messages=[{"role": "user", "content": "Find senior Android jobs in Reston, Virginia, remote, sponsoring H-1B"}]
    )
    result = await job_discovery_specialist(state, _spec_ctx(java=java))
    params = java.list_jobs_params[0]
    assert "android" in str(params.get("query"))
    assert params.get("location") == "Reston"
    assert params.get("work_type") == "REMOTE"
    assert params.get("sponsors_h1b") is True
    # The intro names only the filters actually applied.
    draft = result.get("reply_draft") or ""
    assert "location: Reston" in draft
    assert "Senior AI Engineer" in draft


async def test_job_discovery_no_filters_when_none_mentioned() -> None:
    """F9: a bare 'what jobs are there' passes no filters and the reply
    claims none."""
    java = FakeJava()
    state = CoachState(messages=[{"role": "user", "content": "What job openings are there?"}])
    result = await job_discovery_specialist(state, _spec_ctx(java=java))
    params = java.list_jobs_params[0]
    assert params.get("query") is None
    assert params.get("location") is None
    assert params.get("work_type") is None
    assert params.get("sponsors_h1b") is None
    draft = result.get("reply_draft") or ""
    assert draft.startswith("Here are the jobs I found:")


async def test_job_discovery_does_not_treat_technology_as_location() -> None:
    """F9: 'interested in Java' must not become location=Java."""
    java = FakeJava()
    state = CoachState(messages=[{"role": "user", "content": "Find Java jobs, I am interested in Java"}])
    await job_discovery_specialist(state, _spec_ctx(java=java))
    params = java.list_jobs_params[0]
    assert params.get("location") is None
    assert "java" in str(params.get("query"))


async def test_learning_turn_is_curated_links_only() -> None:
    reset_indexed_cache()
    result = await run_coach("Recommend a Python course for LangGraph", USER_ID, TOKEN, _deps())
    reply = cast(str, result["reply"])
    assert result["specialistsUsed"] == ["learning"]
    assert "freecodecamp" in reply.lower() or "kaggle" in reply.lower()
    assert result["actions"] == []
