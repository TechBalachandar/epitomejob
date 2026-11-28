"""Planner tests: multi-intent decomposition, single-intent preserved,
section synthesis, and one specialist failing without killing the plan."""

from app.graph.planner import build_plan, detect_intents
from app.graph.specialists import SpecialistContext
from app.graph.state import CoachState
from app.graph.supervisor import CoachDeps, run_coach
from app.rag.index import reset_indexed_cache
from tests.fakes import TOKEN, USER_ID, FakeJava, FakeOllama, FakeStore


def _deps(down: bool = True) -> CoachDeps:
    return CoachDeps(java=FakeJava(), llm=FakeOllama(down=down), store=FakeStore())  # type: ignore[arg-type]


# --- plan building -----------------------------------------------------

def test_detect_intents_returns_all_matches_in_dependency_order() -> None:
    assert detect_intents("Find Java jobs in Reston and check my fit") == [
        "job_discovery",
        "matching",
    ]
    # Mention order does not matter: application is always last.
    assert detect_intents("Draft an application and find Java jobs") == [
        "job_discovery",
        "application",
    ]


def test_build_plan_multi_intent_needs_connector() -> None:
    # "and" + two intents -> a multi-intent plan.
    assert build_plan("Find Java jobs in Reston and check my fit", "matching") == [
        "job_discovery",
        "matching",
    ]
    # Two keywords but NO connector -> single intent (the supervisor's route).
    assert build_plan("How well do I match the Senior AI Engineer job?", "matching") == [
        "matching",
    ]
    # One intent -> that specialist alone, connector or not.
    assert build_plan("Find Java jobs in Reston", "job_discovery") == ["job_discovery"]
    # No intent at all -> the supervisor's routed specialist.
    assert build_plan("Hello there", "matching") == ["matching"]


def test_build_plan_application_last() -> None:
    assert build_plan(
        "Find Java jobs in Reston, check my fit, and draft an application", "matching"
    ) == ["job_discovery", "matching", "application"]


# --- end-to-end ----------------------------------------------------------

async def test_multi_intent_turn_runs_both_specialists() -> None:
    reset_indexed_cache()
    result = await run_coach(
        "Find Java jobs in Reston and check my fit for the top one", USER_ID, TOKEN, _deps()
    )
    assert result["specialistsUsed"] == ["job_discovery", "matching"]
    assert "Jobs:" in result["reply"]
    assert "Your fit:" in result["reply"]
    assert "Senior AI Engineer" in result["reply"]
    assert "0.82" in result["reply"]
    assert result["reply"].endswith(
        "Note: the local model was unreachable, so this answer used rules only."
    )


async def test_single_intent_turn_unchanged() -> None:
    """'How well do I match the job?' matches both 'match' and 'job'
    keywords, but without a connector it must stay a single matching
    turn — the behaviour the existing graph tests rely on."""
    reset_indexed_cache()
    result = await run_coach(
        "How well do I match the Senior AI Engineer job?", USER_ID, TOKEN, _deps()
    )
    assert result["specialistsUsed"] == ["matching"]
    assert "Jobs:" not in result["reply"]
    assert "Your fit:" not in result["reply"]


async def test_multi_intent_application_plan() -> None:
    reset_indexed_cache()
    result = await run_coach(
        "Find Java jobs in Reston and draft an application for the top one",
        USER_ID,
        TOKEN,
        _deps(),
    )
    assert result["specialistsUsed"] == ["job_discovery", "application"]
    assert "Jobs:" in result["reply"]
    assert "Application:" in result["reply"]
    assert len(result["actions"]) == 1
    assert result["actions"][0]["type"] == "DRAFT_APPLICATION"


async def test_one_failing_specialist_does_not_kill_the_plan(monkeypatch) -> None:
    """Matching raises; job_discovery's section still lands and the
    reply still completes (with an error note for the failed step)."""
    import app.graph.supervisor as supervisor_mod

    async def _boom(state: CoachState, ctx: SpecialistContext) -> CoachState:
        raise RuntimeError("match service exploded")

    monkeypatch.setitem(supervisor_mod.SPECIALIST_NODES, "matching", _boom)
    reset_indexed_cache()
    result = await run_coach(
        "Find Java jobs in Reston and check my fit", USER_ID, TOKEN, _deps()
    )
    assert result["specialistsUsed"] == ["job_discovery", "matching"]
    assert "Jobs:" in result["reply"]
    assert "Senior AI Engineer" in result["reply"]
    assert "could not finish the matching step" in result["reply"]
