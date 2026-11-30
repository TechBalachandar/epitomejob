"""Cross-service contract tests (Gate 3).

Small, focused pins on the ACTUAL contracts between gateway, backend,
agent-brain, MCP service and Resume Builder — each verified against the
real code, not invented. No Docker, no network, no Ollama, no Temporal,
no Postgres: gateway routes are read from the real YAML, backend
controller paths from the real Kotlin sources, the agent-brain /chat
shape from the real FastAPI app behind a TestClient with fakes.

What is pinned here, and where the contract lives:
  1. Gateway route table <-> backend controllers (gateway application.yml
     vs backend @RequestMapping): every backend-proxied route resolves to
     a real controller, and every controller is reachable via the gateway.
     The one documented exception is /plans, which the gateway YAML
     itself says 404s until a standalone plans endpoint exists.
  2. agent-brain POST /chat request/response shape + X-Request-Id echo
     (the correlation id, Gate 3 Task 1): header wins over the body
     requestId, a missing id is generated, and /chat log records carry
     the id — including on the Temporal path.
  3. Backend -> agent-brain chat contract: backend POSTs /chat with
     Authorization + X-Request-Id (from the MDC trace id) and a
     {message, userId} body; agent-brain accepts exactly that shape.
  4. Approval action contract: the coach proposes MARK_AS_APPLIED
     (post-rename) and the backend executes exactly that action on
     approve; the other two coach actions are UPDATE_PROFILE and
     DRAFT_APPLICATION.
  5. MCP tool names: the seven tools are identical in agent-brain's
     coach_tools.py and the MCP service's tools.py (the canonical copy).
  6. Resume Builder -> agent-brain Co-Pilot contract: the builder posts
     to /resume-builder/copilot, which the agent-brain serves.
"""

from __future__ import annotations

import ast
import logging
import re
import uuid
from pathlib import Path
from typing import cast

import yaml
from fastapi.routing import APIRoute
from fastapi.testclient import TestClient

import app.main as main_mod
from app.coach_tools import ToolContext, apply_to_job
from app.java_client import JavaClient
from app.llm import OllamaClient
from app.main import app
from app.rag.store import RagStore
from tests.fakes import JOB_ID, RESUME_ID, TRACKER_ID, FakeJava, FakeOllama, FakeStore

REPO_ROOT = Path(__file__).resolve().parents[2]
GATEWAY_YML = REPO_ROOT / "gateway-service/src/main/resources/application.yml"
BACKEND_MAIN = REPO_ROOT / "backend/src/main/kotlin"
AGENT_BRAIN_CHAT = REPO_ROOT / "agent-brain/app/main.py"
COACH_TOOLS = REPO_ROOT / "agent-brain/app/coach_tools.py"
MCP_TOOLS = REPO_ROOT / "mcp-service/app/mcp/tools.py"
RB_CONSTANTS = (
    REPO_ROOT / "resume-builder-service/src/main/kotlin/com/epitomejob/resumebuilder/common/constants/AppConstants.kt"
)
BACKEND_CONSTANTS = REPO_ROOT / "backend/src/main/kotlin/com/epitomejob/common/constants/AppConstants.kt"
AGENT_BRAIN_CLIENT = REPO_ROOT / "backend/src/main/kotlin/com/epitomejob/coach/service/AgentBrainClient.kt"
AGENT_BRAIN_CHAT_REQUEST = REPO_ROOT / "backend/src/main/kotlin/com/epitomejob/coach/dto/AgentBrainChatRequest.kt"
RB_COPILOT_PROXY = (
    REPO_ROOT / "resume-builder-service/src/main/kotlin/com/epitomejob/resumebuilder/service/CopilotProxyService.kt"
)

AUTH = {"Authorization": "Bearer test-token"}
USER_ID = "00000000-0000-0000-0000-000000000001"


# -- helpers ---------------------------------------------------------------
def _gateway_routes() -> list[dict[str, object]]:
    data = yaml.safe_load(GATEWAY_YML.read_text())
    routes = data["spring"]["cloud"]["gateway"]["server"]["webflux"]["routes"]
    assert isinstance(routes, list) and routes, "gateway route table must not be empty"
    return routes


def _route_path_prefix(route: dict[str, object]) -> str:
    predicates = cast(list[object], route.get("predicates") or [])
    paths = [str(p) for p in predicates if str(p).startswith("Path=")]
    assert len(paths) == 1, f"route {route.get('id')} must have exactly one Path predicate"
    path = paths[0][len("Path=") :]
    assert path.endswith("/**"), f"route {route.get('id')} path must end /**: {path}"
    return path[: -len("/**")]


def _backend_controller_bases() -> set[str]:
    bases = set()
    for kt in BACKEND_MAIN.rglob("*.kt"):
        for match in re.finditer(r'@RequestMapping\("([^"]+)"\)', kt.read_text()):
            bases.add(match.group(1))
    return bases


def _async_def_names(path: Path) -> set[str]:
    tree = ast.parse(path.read_text())
    return {
        node.name for node in ast.walk(tree) if isinstance(node, ast.AsyncFunctionDef) and not node.name.startswith("_")
    }


def _const_string(path: Path, name: str) -> str:
    src = path.read_text()
    match = re.search(rf'const val {re.escape(name)}\s*=\s*"([^"]+)"', src)
    if match:
        return match.group(1)
    # Gate 3 split: AppConstants.kt re-exports feature-owned constants
    # (const val NAME = <Group>Constants.NAME); resolve the literal in
    # the owning file in the same directory.
    reexport = re.search(rf"const val {re.escape(name)}\s*=\s*(\w+)\.{re.escape(name)}", src)
    assert reexport, f"{name} not found in {path}"
    return _const_string(path.parent / f"{reexport.group(1)}.kt", name)


async def _fake_validate(token: str, java_base_url: str, client=None):  # type: ignore[no-untyped-def]
    return {"userId": USER_ID, "headline": "Java Developer"}


def _client() -> TestClient:
    return TestClient(app, raise_server_exceptions=False)


# -- 1. gateway route table <-> backend controllers -------------------------
def test_gateway_backend_routes_match_real_controllers() -> None:
    """Every gateway route proxied to the backend must name a path a real
    backend controller serves — except /plans, which the gateway YAML
    documents as forward-compatible (404s until a standalone plans
    endpoint exists)."""
    routes = _gateway_routes()
    backend_routes = [r for r in routes if str(r.get("uri")) == "lb://epitomejob-backend"]
    assert len(backend_routes) >= 11, "expected the backend route set, got: " + str(
        [r.get("id") for r in backend_routes]
    )
    bases = _backend_controller_bases()
    assert bases, "no backend @RequestMapping bases found — parser or tree moved?"
    # The /plans exception is documented in the gateway YAML header comment.
    documented_exceptions = {"/plans"}
    assert "/plans" not in bases, "a /plans controller now exists — drop the exception"
    for route in backend_routes:
        prefix = _route_path_prefix(route)
        assert prefix in bases or prefix in documented_exceptions, (
            f"gateway route {route.get('id')} ({prefix}) has no backend controller"
        )


def test_gateway_covers_every_backend_controller() -> None:
    """Reverse direction: no backend controller is unreachable because
    the gateway forgot its route."""
    routes = _gateway_routes()
    prefixes = {_route_path_prefix(r) for r in routes}
    for base in sorted(_backend_controller_bases()):
        assert base in prefixes, f"backend controller {base} has no gateway route"


def test_gateway_non_backend_targets() -> None:
    """coach rides the backend route; /mcp and /resume-builder go to
    their own services — and the Resume Builder service really serves
    under the /resume-builder prefix the gateway preserves."""
    by_id = {str(r.get("id")): r for r in _gateway_routes()}
    assert by_id["coach"]["uri"] == "lb://epitomejob-backend"
    assert by_id["mcp"]["uri"] == "http://mcp-server:8001"
    assert by_id["resume-builder"]["uri"] == "lb://resume-builder-service"
    assert _const_string(RB_CONSTANTS, "BASE") == "/resume-builder"


# -- 2. agent-brain /chat shape + correlation id ---------------------------
def test_chat_shape_and_request_id_echo(monkeypatch) -> None:  # type: ignore[no-untyped-def]
    """POST /chat returns the contract shape and echoes the correlation
    id on X-Request-Id — the same header the backend forwards."""
    seen: dict[str, str | None] = {}

    async def _done(message, user_id, token, request_id=None):  # type: ignore[no-untyped-def]
        seen["request_id"] = request_id
        return main_mod.TemporalOutcome(
            status="done",
            result={
                "reply": "hello",
                "citations": [],
                "actions": [],
                "specialistsUsed": ["matching"],
            },
        )

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "_run_via_temporal", _done)
    client = _client()

    # Header id is echoed and is the id the Temporal path receives.
    resp = client.post(
        "/chat",
        json={"message": "hi", "userId": USER_ID},
        headers={**AUTH, "X-Request-Id": "req-123"},
    )
    assert resp.status_code == 200
    assert resp.headers["X-Request-Id"] == "req-123"
    assert seen["request_id"] == "req-123"
    body = resp.json()
    assert set(body) == {"reply", "citations", "actions", "specialistsUsed"}
    assert body["reply"] == "hello"

    # Header wins over the body requestId.
    resp = client.post(
        "/chat",
        json={"message": "hi", "userId": USER_ID, "requestId": "body-id"},
        headers={**AUTH, "X-Request-Id": "header-id"},
    )
    assert resp.status_code == 200
    assert resp.headers["X-Request-Id"] == "header-id"
    assert seen["request_id"] == "header-id"

    # Body requestId alone is honoured.
    resp = client.post(
        "/chat",
        json={"message": "hi", "userId": USER_ID, "requestId": "body-only"},
        headers=AUTH,
    )
    assert resp.status_code == 200
    assert resp.headers["X-Request-Id"] == "body-only"
    assert seen["request_id"] == "body-only"

    # No id anywhere: the server generates a UUID and echoes it.
    resp = client.post("/chat", json={"message": "hi", "userId": USER_ID}, headers=AUTH)
    assert resp.status_code == 200
    generated = resp.headers["X-Request-Id"]
    uuid.UUID(generated)  # raises unless UUID-shaped
    assert seen["request_id"] == generated


def test_chat_log_record_carries_request_id(monkeypatch, caplog) -> None:  # type: ignore[no-untyped-def]
    """Gate 3 Task 1: a /chat log record carries the request id as
    record.request_id (and in the message text, for console formats
    that do not print record attributes)."""

    async def _no_temporal(message, user_id, token, request_id=None):  # type: ignore[no-untyped-def]
        return None

    async def _fake_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        return {"reply": "hi", "citations": [], "actions": [], "specialistsUsed": []}

    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "_run_via_temporal", _no_temporal)
    monkeypatch.setattr(main_mod, "run_coach", _fake_run)
    with caplog.at_level(logging.INFO, logger="app.main"):
        resp = _client().post(
            "/chat",
            json={"message": "hi", "userId": USER_ID},
            headers={**AUTH, "X-Request-Id": "req-log-1"},
        )
    assert resp.status_code == 200
    assert resp.headers["X-Request-Id"] == "req-log-1"
    chat_records = [r for r in caplog.records if r.name == "app.main"]
    assert chat_records, "expected /chat to log via app.main"
    assert any(getattr(r, "request_id", None) == "req-log-1" for r in chat_records), (
        "no /chat log record carried request_id=req-log-1"
    )
    assert any("request_id=req-log-1" in r.getMessage() for r in chat_records)


def test_temporal_path_log_carries_request_id(monkeypatch, caplog) -> None:  # type: ignore[no-untyped-def]
    """The Temporal path logs the request id too: a post-start result
    failure returns pending and the warning names the request id."""

    class FakeHandle:
        async def result(self):  # type: ignore[no-untyped-def]
            raise RuntimeError("result RPC broke")

    class FakeTemporalClient:
        async def start_workflow(self, *args: object, id: str = "", **kwargs: object):  # type: ignore[no-untyped-def]
            return FakeHandle()

        def get_workflow_handle(self, workflow_id: str):  # type: ignore[no-untyped-def]
            return FakeHandle()

    class FakeVault:
        def put(self, user_id: str, token: str, ttl_seconds: int = 900) -> str:
            return "vault-1"

    class FakeRequestStore:
        def claim(self, user_id, request_id, workflow_id, message_hash):  # type: ignore[no-untyped-def]
            from app.temporal.request_store import STATUS_IN_FLIGHT, ClaimResult

            return ClaimResult(True, workflow_id, message_hash, STATUS_IN_FLIGHT, None)

        def complete(self, user_id, request_id, result):  # type: ignore[no-untyped-def]
            pass

        def mark_failed(self, user_id, request_id):  # type: ignore[no-untyped-def]
            pass

    async def _connect(address):  # type: ignore[no-untyped-def]
        return FakeTemporalClient()

    async def _must_not_run(message, user_id, token, deps):  # type: ignore[no-untyped-def]
        raise AssertionError("in-process fallback must not run after start")

    monkeypatch.setattr("temporalio.client.Client.connect", _connect)
    monkeypatch.setattr("app.temporal.token_vault.get_vault", lambda: FakeVault())
    monkeypatch.setattr(main_mod, "get_request_store", lambda: FakeRequestStore())
    monkeypatch.setattr(main_mod, "validate_token", _fake_validate)
    monkeypatch.setattr(main_mod, "run_coach", _must_not_run)
    with caplog.at_level(logging.WARNING, logger="app.main"):
        resp = _client().post(
            "/chat",
            json={"message": "hi", "userId": USER_ID, "requestId": "req-temp-1"},
            headers=AUTH,
        )
    assert resp.status_code == 200
    assert resp.json()["pendingWorkflowId"] == f"coach-{USER_ID}-req-temp-1"
    pending_records = [r for r in caplog.records if r.name == "app.main" and "pending" in r.getMessage()]
    assert pending_records, "expected a pending warning on the Temporal path"
    assert any(getattr(r, "request_id", None) == "req-temp-1" for r in pending_records), (
        "Temporal-path log record did not carry request_id=req-temp-1"
    )
    assert any("request_id=req-temp-1" in r.getMessage() for r in pending_records)


# -- 3. backend -> agent-brain chat contract --------------------------------
def test_backend_agent_brain_chat_contract() -> None:
    """The backend's outbound /chat call and agent-brain's /chat endpoint
    agree: POST /chat, Bearer <redacted> Authorization, {message, userId}
    JSON body — and the backend forwards X-Request-Id from the MDC
    request ID (TraceIdFilter) so the id survives backend -> agent-brain."""
    client_src = AGENT_BRAIN_CLIENT.read_text()
    # ktlint may wrap the chained MDC call across lines; collapse whitespace
    # so the source pins survive formatting.
    compact = " ".join(client_src.split())
    assert "AppConstants.Coach.CHAT_PATH" in compact
    assert "AppConstants.Http.AUTHORIZATION_HEADER" in compact
    assert "AppConstants.Http.REQUEST_ID_HEADER" in compact
    assert re.search(r"MDC\s*\.get\(AppConstants\.Http\.REQUEST_ID_MDC_KEY\)", client_src)
    assert _const_string(BACKEND_CONSTANTS, "CHAT_PATH") == "/chat"
    assert _const_string(BACKEND_CONSTANTS, "REQUEST_ID_HEADER") == "X-Request-Id"
    assert _const_string(BACKEND_CONSTANTS, "REQUEST_ID_MDC_KEY") == "requestId"

    # The body the backend sends is exactly what agent-brain accepts.
    dto = AGENT_BRAIN_CHAT_REQUEST.read_text()
    assert "val message: String" in dto and "val userId: String" in dto
    from app.main import ChatRequest

    req = ChatRequest(message="hi", userId=USER_ID, requestId="req-1")
    assert req.model_dump() == {"message": "hi", "userId": USER_ID, "requestId": "req-1"}
    # agent-brain serves the route the backend calls.
    chat_routes = [r for r in app.routes if getattr(r, "path", None) == "/chat"]
    assert len(chat_routes) == 1
    chat_methods = cast(APIRoute, chat_routes[0]).methods
    assert chat_methods is not None and "POST" in chat_methods


# -- 4. approval action contract --------------------------------------------
def test_approval_action_contract_mark_as_applied() -> None:
    """Post-rename contract: the coach proposes MARK_AS_APPLIED, and the
    backend executes exactly that action on approve — nothing else
    executes server-side."""
    assert _const_string(BACKEND_CONSTANTS, "ACTION_MARK_AS_APPLIED") == "MARK_AS_APPLIED"
    approval_service = (
        REPO_ROOT / "backend/src/main/kotlin/com/epitomejob/approval/service/ApprovalService.kt"
    ).read_text()
    assert "AppConstants.Approval.ACTION_MARK_AS_APPLIED == approval.action" in approval_service
    assert "executeMarkAsApplied(approval)" in approval_service
    # The coach's apply path proposes that same action (behavioural, not
    # just a string in a file): FakeJava records the proposal.
    assert "MARK_AS_APPLIED" in COACH_TOOLS.read_text()
    assert "MARK_AS_APPLIED" in MCP_TOOLS.read_text()


async def test_apply_to_job_proposes_mark_as_applied() -> None:
    java = FakeJava()
    ctx = ToolContext(
        java=cast(JavaClient, java),
        store=cast(RagStore, FakeStore()),
        llm=cast(OllamaClient, FakeOllama(down=True)),
        token="tok",
        user_id="00000000-0000-0000-0000-000000000001",
    )
    result = await apply_to_job(ctx, JOB_ID)
    assert result == {"status": "proposed", "approvalId": "approval-1"}
    assert java.proposals[0]["action"] == "MARK_AS_APPLIED"
    assert java.proposals[0]["payload"] == {
        "jobId": JOB_ID,
        "resumeId": RESUME_ID,
        "trackerId": TRACKER_ID,
    }


def test_coach_proposes_only_known_approval_actions() -> None:
    """The three actions the coach can propose are exactly the ones the
    backend labels: MARK_AS_APPLIED, UPDATE_PROFILE, DRAFT_APPLICATION."""
    for action in ("MARK_AS_APPLIED", "UPDATE_PROFILE", "DRAFT_APPLICATION"):
        assert f'"{action}"' in COACH_TOOLS.read_text(), f"coach never proposes {action}"
        assert f"ACTION_{action}" in BACKEND_CONSTANTS.read_text(), f"backend has no constant for {action}"
    assert "APPLY_JOB" not in COACH_TOOLS.read_text(), (
        "APPLY_JOB is the pre-rename name — the coach must propose MARK_AS_APPLIED"
    )


# -- 5. MCP tool names -------------------------------------------------------
def test_mcp_tool_names_match_coach_tools() -> None:
    """The seven MCP tools are the same seven functions in agent-brain's
    coach_tools.py and the MCP service's tools.py — the canonical copy
    moved verbatim (see the tools.py header). A name drifting in one
    copy breaks the coach's tool calls."""
    expected = {
        "search_jobs",
        "parse_resume",
        "match_score",
        "ask_docs",
        "update_profile",
        "draft_application",
        "apply_to_job",
    }
    assert _async_def_names(COACH_TOOLS) == expected
    assert _async_def_names(MCP_TOOLS) == expected


# -- 6. Resume Builder -> agent-brain Co-Pilot contract ---------------------
def test_resume_builder_copilot_contract() -> None:
    """The builder posts Co-Pilot work to /resume-builder/copilot and
    agent-brain serves exactly that route."""
    assert _const_string(RB_CONSTANTS, "COPILOT_PATH") == "/resume-builder/copilot"
    assert "COPILOT_PATH" in RB_COPILOT_PROXY.read_text()
    copilot_routes = [r for r in app.routes if getattr(r, "path", None) == "/resume-builder/copilot"]
    assert len(copilot_routes) == 1
    copilot_methods = cast(APIRoute, copilot_routes[0]).methods
    assert copilot_methods is not None and "POST" in copilot_methods
