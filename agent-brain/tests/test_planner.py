"""Planner tests: multi-intent decomposition, single-intent preserved,
section synthesis, and one specialist failing without killing the plan."""

from typing import cast

from app.graph.planner import build_plan, detect_intents
from app.graph.specialists import SpecialistContext
from app.graph.state import CoachState
from app.graph.supervisor import CoachDeps, run_coach
from app.java_client import JavaClient
from app.llm import OllamaClient
from app.rag.index import reset_indexed_cache
from app.rag.store import RagStore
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
    assert build_plan("Find Java jobs in Reston, check my fit, and draft an application", "matching") == [
        "job_discovery",
        "matching",
        "application",
    ]


# --- end-to-end ----------------------------------------------------------


async def test_multi_intent_turn_runs_both_specialists() -> None:
    reset_indexed_cache()
    result = await run_coach("Find Java jobs in Reston and check my fit for the top one", USER_ID, TOKEN, _deps())
    reply = cast(str, result["reply"])
    assert result["specialistsUsed"] == ["job_discovery", "matching"]
    assert "Jobs:" in reply
    assert "Your fit:" in reply
    assert "Senior AI Engineer" in reply
    assert "0.82" in reply
    assert reply.endswith("Note: the local model was unreachable, so this answer used rules only.")


async def test_single_intent_turn_unchanged() -> None:
    """'How well do I match the job?' matches both 'match' and 'job'
    keywords, but without a connector it must stay a single matching
    turn — the behaviour the existing graph tests rely on."""
    reset_indexed_cache()
    result = await run_coach("How well do I match the Senior AI Engineer job?", USER_ID, TOKEN, _deps())
    reply = cast(str, result["reply"])
    assert result["specialistsUsed"] == ["matching"]
    assert "Jobs:" not in reply
    assert "Your fit:" not in reply


async def test_multi_intent_application_plan() -> None:
    reset_indexed_cache()
    result = await run_coach(
        "Find Java jobs in Reston and draft an application for the top one",
        USER_ID,
        TOKEN,
        _deps(),
    )
    assert result["specialistsUsed"] == ["job_discovery", "application"]
    reply = cast(str, result["reply"])
    actions = cast(list[dict[str, object]], result["actions"])
    assert "Jobs:" in reply
    assert "Application:" in reply
    assert len(actions) == 1
    assert actions[0]["type"] == "DRAFT_APPLICATION"


# --- handoff (ChatGPT review: specialists must act on the SAME jobs) -----

JOB_A_ID = "10000000-0000-0000-0000-000000000001"
JOB_B_ID = "10000000-0000-0000-0000-000000000002"
JOB_C_ID = "10000000-0000-0000-0000-000000000003"


def _job_a() -> dict[str, object]:
    return {
        "id": JOB_A_ID,
        "title": "Senior AI Engineer",
        "company": "Acme Health",
        "location": "Reston, VA",
        "workType": "REMOTE",
        "salaryMin": 150000,
        "salaryMax": 190000,
        "currency": "USD",
        "sponsorsH1b": True,
        "skills": ["Python", "LangGraph"],
        "summary": "Build agentic AI.",
        "role": "AI Engineer",
        "postedAt": None,
    }


def _job_b() -> dict[str, object]:
    return {
        "id": JOB_B_ID,
        "title": "Machine Learning Engineer",
        "company": "Acme Health",
        "location": "Reston, VA",
        "workType": "REMOTE",
        "salaryMin": 140000,
        "salaryMax": 180000,
        "currency": "USD",
        "sponsorsH1b": True,
        "skills": ["Python", "PyTorch"],
        "summary": "Build ML models.",
        "role": "ML Engineer",
        "postedAt": None,
    }


def _job_c() -> dict[str, object]:
    return {
        "id": JOB_C_ID,
        "title": "Data Analyst",
        "company": "Beta Corp",
        "location": "Herndon, VA",
        "workType": "HYBRID",
        "salaryMin": 90000,
        "salaryMax": 120000,
        "currency": "USD",
        "sponsorsH1b": False,
        "skills": ["SQL"],
        "summary": "Analyse data.",
        "role": "Data Analyst",
        "postedAt": None,
    }


class _ShiftingFakeJava(FakeJava):
    """list_jobs returns a different job on each call.

    Call 1 is the lazy RAG indexing in run_coach (job A — discarded).
    Call 2 is job_discovery's search (job B — the discovered job).
    Call 3+ is a fresh search by a later specialist (job C — the wrong
    job). So if a specialist does its own search instead of using the
    handoff, it sees job C, and the reply and the recorded calls
    reveal it. get_job answers by id, so a handoff lookup for job B
    still returns job B even after the first search.
    """

    def __init__(self) -> None:
        super().__init__()
        self.match_calls: list[str] = []
        self._list_calls = 0

    async def list_jobs(self, **kwargs: object) -> list[dict[str, object]]:
        self.calls.append("list_jobs")
        self.list_jobs_params.append(dict(kwargs))
        self._list_calls += 1
        if self._list_calls == 1:
            return [_job_a()]
        if self._list_calls == 2:
            return [_job_b()]
        return [_job_c()]

    async def get_job(self, job_id: str) -> dict[str, object]:
        self.calls.append("get_job")
        by_id = {JOB_A_ID: _job_a(), JOB_B_ID: _job_b(), JOB_C_ID: _job_c()}
        return by_id.get(str(job_id), _job_a())

    async def get_match(self, job_id: str) -> dict[str, object]:
        self.calls.append("get_match")
        self.match_calls.append(str(job_id))
        return {"jobId": str(job_id), "score": 0.82, "reasons": ["Java + Spring Boot"], "gaps": ["Python"]}


def _shifting_deps() -> tuple[CoachDeps, _ShiftingFakeJava]:
    fake = _ShiftingFakeJava()
    return CoachDeps(java=fake, llm=FakeOllama(down=True), store=FakeStore()), fake  # type: ignore[arg-type]


async def test_handoff_matching_scores_discovered_jobs() -> None:
    """P0: matching must score the jobs job_discovery found (job B),
    not run a fresh search that returns a different job (job C)."""
    reset_indexed_cache()
    deps, fake = _shifting_deps()
    result = await run_coach("Find Java jobs in Reston and check my fit for the top one", USER_ID, TOKEN, deps)
    reply = cast(str, result["reply"])
    assert result["specialistsUsed"] == ["job_discovery", "matching"]
    assert fake.match_calls == [JOB_B_ID]
    assert "Machine Learning Engineer" in reply
    assert "Data Analyst" not in reply


async def test_handoff_application_uses_selected_job() -> None:
    """P0: application must propose for the discovered job (job B),
    not a fresh search that returns a different job (job C)."""
    reset_indexed_cache()
    deps, fake = _shifting_deps()
    result = await run_coach(
        "Find Java jobs in Reston and draft an application for the top one",
        USER_ID,
        TOKEN,
        deps,
    )
    assert result["specialistsUsed"] == ["job_discovery", "application"]
    proposals = [p for p in fake.proposals if p["action"] == "DRAFT_APPLICATION"]
    assert len(proposals) == 1
    payload = cast(dict[str, object], proposals[0]["payload"])
    assert payload["jobId"] == JOB_B_ID
    assert "Data Analyst" not in cast(str, result["reply"])


async def test_handoff_application_uses_selected_resume() -> None:
    """P0: application must propose with the resume the resume step
    selected this turn, not re-resolve the latest READY resume."""
    from app.graph.specialists import SpecialistContext, application_specialist

    class _TwoResumeFakeJava(FakeJava):
        async def list_resumes(self) -> list[dict[str, object]]:  # type: ignore[override]
            return [
                {"id": "resume-latest", "status": "READY"},
                {"id": "resume-selected", "status": "READY"},
            ]

    fake = _TwoResumeFakeJava()
    ctx = SpecialistContext(
        java=cast(JavaClient, fake),
        store=cast(RagStore, FakeStore()),
        llm=cast(OllamaClient, FakeOllama(down=True)),
        token=TOKEN,
        user_id=USER_ID,
    )
    state = CoachState(
        messages=[{"role": "user", "content": "draft an application for the top one"}],
        user_id=USER_ID,
        token=TOKEN,
        discovered_jobs=[_job_b()],
        selected_job_id=JOB_B_ID,
        selected_resume_id="resume-selected",
    )
    result = await application_specialist(state, ctx)
    proposals = [p for p in fake.proposals if p["action"] == "DRAFT_APPLICATION"]
    assert len(proposals) == 1
    payload = cast(dict[str, object], proposals[0]["payload"])
    assert payload["jobId"] == JOB_B_ID
    assert payload["resumeId"] == "resume-selected"
    assert result.get("selected_resume_id") == "resume-selected"


# --- negation + incidental keywords (ChatGPT review) ---------------------


def test_negated_intent_is_excluded() -> None:
    assert detect_intents("I don't want to apply, and I need interview prep") == ["interview"]
    assert build_plan("I don't want to apply, and I need interview prep", "interview") == ["interview"]
    assert detect_intents("I do not need interview prep, just find me Java jobs") == ["job_discovery"]


def test_incidental_job_mention_is_not_discovery() -> None:
    # "I have a job" is possession, not a search request.
    assert detect_intents("I have a job and want to improve my resume") == ["resume"]
    # With a search verb it IS a search request.
    assert detect_intents("I have a job and want to find a new one") == ["job_discovery"]


def test_all_six_intents_in_dependency_order() -> None:
    intents = detect_intents(
        "Review my resume and find Java jobs and check my fit and practice "
        "interview questions and suggest courses and draft an application"
    )
    assert intents == [
        "resume",
        "job_discovery",
        "matching",
        "interview",
        "learning",
        "application",
    ]


def test_duplicate_keywords_run_once() -> None:
    assert build_plan("find jobs and find more jobs and check my fit", "matching") == [
        "job_discovery",
        "matching",
    ]


# --- outcomes + empty results --------------------------------------------


async def test_failed_section_is_labelled_not_completed(monkeypatch) -> None:
    """A FAILED section's label says so, so the reply never implies a
    step succeeded when it did not."""
    import app.graph.supervisor as supervisor_mod

    async def _boom(state: CoachState, ctx: SpecialistContext) -> CoachState:
        raise RuntimeError("match service exploded")

    monkeypatch.setitem(supervisor_mod.SPECIALIST_NODES, "matching", _boom)
    reset_indexed_cache()
    result = await run_coach("Find Java jobs in Reston and check my fit", USER_ID, TOKEN, _deps())
    reply = cast(str, result["reply"])
    assert result["specialistsUsed"] == ["job_discovery", "matching"]
    assert "Jobs:" in reply
    assert "Senior AI Engineer" in reply
    assert "Your fit (not completed):" in reply
    assert "could not finish the matching step" in reply


async def test_empty_discovery_reports_empty(monkeypatch) -> None:
    """When no jobs are found, discovery says so and matching and
    application report the same, instead of inventing a job."""

    class _NoJobs(FakeJava):
        async def list_jobs(self, **kwargs: object) -> list[dict[str, object]]:
            self.calls.append("list_jobs")
            return []

    deps = CoachDeps(java=_NoJobs(), llm=FakeOllama(down=True), store=FakeStore())  # type: ignore[arg-type]
    reset_indexed_cache()
    result = await run_coach(
        "Find Java jobs in Reston, check my fit, and draft an application",
        USER_ID,
        TOKEN,
        deps,
    )
    assert "did not find jobs" in cast(str, result["reply"])
    assert "could not load jobs to score" in cast(str, result["reply"])
    assert "could not find a job to apply to" in cast(str, result["reply"])
