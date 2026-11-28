# Phase 5B (MCP split): RELOCATED verbatim from app/mcp/tools.py.
# agent-brain's /chat specialists call these functions in-process, so the
# tool implementations cannot leave agent-brain with the FastMCP server —
# only the server (app/mcp/server.py) and the package (app/mcp/) leave.
# The canonical MCP exposure of these same 7 tools now lives in
# mcp-service/app/mcp/tools.py. Same functions, same behaviour, same
# write rule: update_profile / draft_application / apply_to_job NEVER write
# directly; each proposes a Java approval and returns
# {status: "proposed", approvalId}. No blind auto-apply, ever.

"""MCP tools (contract §4) — seven tools, exactly these names.

Each tool is a plain async Python function taking a :class:`ToolContext`
(the caller's token, userId, and clients). The FastMCP SSE server in
``app/mcp/server.py`` is a thin wrapper around these functions.

Write rule (applies to update_profile / draft_application / apply_to_job):
NEVER write directly. Each proposes a Java approval (``POST /approvals``)
and returns ``{status: "proposed", approvalId}``. Only the user approves.
No blind auto-apply, ever.
"""

from __future__ import annotations

import asyncio
import logging
from dataclasses import dataclass

from app.java_client import JavaClient, JavaClientError
from app.llm import OllamaClient
from app.rag.store import RagChunk, RagStore

logger = logging.getLogger(__name__)

# ProfileUpdateRequest fields, verified against the W2 Java tree
# (ProfileUpdateRequest: headline, summary, location, workType,
# salaryMin, salaryMax — all optional, null means "leave unchanged").
PROFILE_FIELDS: frozenset[str] = frozenset(
    {"headline", "summary", "location", "workType", "salaryMin", "salaryMax"}
)

MAX_TEXT_PREVIEW = 4000
MAX_DRAFT_PREVIEW = 500


class ToolError(ValueError):
    """Tool argument validation failure — returned as an error result, never a crash."""


@dataclass
class ToolContext:
    java: JavaClient
    store: RagStore | None
    llm: OllamaClient
    token: str
    user_id: str


def _trim_job(job: dict[str, object]) -> dict[str, object]:
    """Trimmed JobDto per contract §4 (search_jobs return shape)."""
    return {
        "id": job.get("id"),
        "title": job.get("title"),
        "company": job.get("company"),
        "location": job.get("location"),
        "workType": job.get("workType"),
        "salaryMin": job.get("salaryMin"),
        "salaryMax": job.get("salaryMax"),
        "sponsorsH1b": job.get("sponsorsH1b"),
        "skills": job.get("skills") or [],
    }


async def search_jobs(
    ctx: ToolContext,
    query: str | None = None,
    location: str | None = None,
    work_type: str | None = None,
    sponsors_h1b: bool | None = None,
    limit: int = 10,
) -> list[dict[str, object]]:
    """Java GET /jobs with the token. ``limit`` defaults to 10, max 20."""
    if limit < 1 or limit > 20:
        raise ToolError(f"limit must be between 1 and 20, got {limit}")
    jobs = await ctx.java.list_jobs(
        query=query, location=location, work_type=work_type,
        sponsors_h1b=sponsors_h1b, size=limit,
    )
    return [_trim_job(job) for job in jobs[:limit]]


async def parse_resume(ctx: ToolContext, resume_id: str) -> dict[str, object]:
    """Java GET /resumes/{id}/text. Returns preview + counts."""
    if not resume_id or not str(resume_id).strip():
        raise ToolError("resumeId is required")
    doc = await ctx.java.get_resume_text(str(resume_id))
    text = str(doc.get("text", "") or "")
    return {
        "resumeId": str(doc.get("resumeId", resume_id)),
        "textPreview": text[:MAX_TEXT_PREVIEW],
        "charCount": len(text),
        "truncated": len(text) > MAX_TEXT_PREVIEW,
    }


async def match_score(ctx: ToolContext, job_id: str) -> dict[str, object]:
    """Java GET /matches/{jobId}. Returns {jobId, score, reasons, gaps} verbatim."""
    if not job_id or not str(job_id).strip():
        raise ToolError("jobId is required")
    result = await ctx.java.get_match(str(job_id))
    return dict(result)


async def ask_docs(ctx: ToolContext, query: str, top_k: int = 5) -> dict[str, object]:
    """RAG query (§5). Returns {chunks: [{docId, text, score, source}]}.

    Tenant isolation (P0): only the caller's own resumes + public jobs.
    The resume ids come from the Java backend (the caller's own list).
    If that list cannot be fetched for any reason, fail closed to job-only
    results rather than risk leaking another user's resume.
    """
    if not query or not query.strip():
        raise ToolError("query is required")
    if top_k < 1 or top_k > 10:
        raise ToolError(f"topK must be between 1 and 10, got {top_k}")
    if ctx.store is None:
        return {"chunks": []}
    try:
        resumes = await ctx.java.list_resumes()
        resume_ids = frozenset(str(r.get("id")) for r in resumes if r.get("id"))
    except Exception:  # noqa: BLE001 — fail closed to job-only on any fetch failure
        logger.warning("ask_docs: could not list resumes — returning job-only chunks")
        resume_ids = frozenset()
    embeddings = await ctx.llm.embed([query])
    if embeddings is None:
        logger.warning("ask_docs: Ollama embeddings down — returning no chunks")
        return {"chunks": []}
    # F10: the store is sync psycopg — run it off the event loop.
    chunks: list[RagChunk] = await asyncio.to_thread(
        ctx.store.query_hybrid, query, embeddings[0], top_k=top_k, resume_ids=resume_ids
    )
    return {
        "chunks": [
            {"docId": c.doc_id, "text": c.text, "score": c.score, "source": c.source}
            for c in chunks
        ]
    }


async def update_profile(ctx: ToolContext, fields: dict[str, object]) -> dict[str, object]:
    """NEVER writes directly. Proposes Java approval UPDATE_PROFILE.

    ``fields`` may only contain ProfileUpdateRequest fields.
    """
    if not isinstance(fields, dict) or not fields:
        raise ToolError("fields must be a non-empty object")
    unknown = sorted(set(fields) - PROFILE_FIELDS)
    if unknown:
        raise ToolError(
            f"unknown profile field(s): {', '.join(unknown)}; "
            f"allowed: {', '.join(sorted(PROFILE_FIELDS))}"
        )
    for key in ("salaryMin", "salaryMax"):
        if key in fields:
            value = fields[key]
            if not isinstance(value, int) or isinstance(value, bool) or value < 0:
                raise ToolError(f"{key} must be a non-negative integer")
    for key in ("headline", "summary", "location", "workType"):
        if key in fields and not isinstance(fields[key], str):
            raise ToolError(f"{key} must be a string")
    approval = await ctx.java.propose_approval("UPDATE_PROFILE", {"fields": fields})
    return {"status": "proposed", "approvalId": approval.get("id")}


async def _latest_resume_id(ctx: ToolContext) -> str | None:
    """Latest READY resume id, or None when the user has no READY resume.

    F11: a PROCESSING/FAILED resume is never a substitute — drafting or
    applying against one produces an empty or broken application.
    """
    resumes = await ctx.java.list_resumes()
    if not resumes:
        return None
    ready = [r for r in resumes if str(r.get("status", "")).upper() == "READY"]
    if not ready:
        return None
    chosen = ready[0]
    return str(chosen.get("id")) if chosen.get("id") else None


async def _resolve_ready_resume_id(ctx: ToolContext, resume_id: str | None) -> str | None:
    """Resolve the resume to use for a draft/application.

    An explicitly passed id is verified READY (ToolError otherwise);
    otherwise the latest READY resume, or None when the user has none.
    """
    if resume_id:
        resume_id = str(resume_id)
        resumes = await ctx.java.list_resumes()
        match = next((r for r in resumes if str(r.get("id")) == resume_id), None)
        if match is None:
            raise ToolError(f"resume {resume_id} not found for this user")
        status = str(match.get("status", "")).upper()
        if status != "READY":
            raise ToolError(
                f"resume {resume_id} is {status or 'not ready'} — wait for it to "
                "finish processing before using it for an application"
            )
        return resume_id
    return await _latest_resume_id(ctx)


async def _tracker_id_for_job(ctx: ToolContext, job_id: str) -> str | None:
    """The tracker entry id for this job, or None when the user has not
    tracked it yet (the backend resolves it on approval).

    F6: the approvals page keys its tracker update off ``trackerId``, so
    a Coach-generated APPLY_JOB approval must carry it or the tracker is
    never updated.
    """
    try:
        entries = await ctx.java.get_tracker()
    except Exception as exc:  # noqa: BLE001 - tracker is nice-to-have here
        logger.warning("apply_to_job: tracker lookup failed: %s", exc)
        return None
    for entry in entries:
        if str(entry.get("jobId", "")) == job_id:
            tracker_id = entry.get("id")
            return str(tracker_id) if tracker_id else None
    return None


async def draft_application(
    ctx: ToolContext, job_id: str, resume_id: str | None = None
) -> dict[str, object]:
    """LLM drafts application text grounded in resume + job + profile, then
    proposes Java approval DRAFT_APPLICATION. Never writes directly."""
    if not job_id or not str(job_id).strip():
        raise ToolError("jobId is required")
    job_id = str(job_id)
    resolved_resume = await _resolve_ready_resume_id(ctx, resume_id)
    if not resolved_resume:
        raise ToolError(
            "no READY resume found — upload a resume and wait for it to "
            "finish processing before drafting an application"
        )
    job = await ctx.java.get_job(job_id)
    resume_text = ""
    try:
        doc = await ctx.java.get_resume_text(str(resolved_resume))
        resume_text = str(doc.get("text", "") or "")
    except JavaClientError as exc:
        logger.warning("draft_application: resume text unavailable: %s", exc)
    profile: dict[str, object] = {}
    try:
        profile = await ctx.java.get_profile()
    except Exception as exc:  # noqa: BLE001 - profile is nice-to-have here
        logger.warning("draft_application: profile unavailable: %s", exc)
    draft = await ctx.llm.chat(
        [
            {
                "role": "system",
                "content": (
                    "You write a short, honest job application / cover letter. "
                    "Use only facts from the resume, job and profile below. "
                    "Do not invent experience, skills or qualifications. "
                    "Keep it under 250 words."
                ),
            },
            {
                "role": "user",
                "content": (
                    f"Job: {job.get('title')} at {job.get('company')}. "
                    f"Summary: {job.get('summary', '')}\n"
                    f"Resume (first 4000 chars): {resume_text[:4000]}\n"
                    f"Profile headline: {profile.get('headline', '')}"
                ),
            },
        ]
    )
    if draft is None:
        draft = (
            f"Dear {job.get('company', '')} hiring team,\n\n"
            f"I am applying for the {job.get('title')} role. "
            "My resume (attached in EpitomeJob) sets out my experience for this role, "
            "and I would welcome the chance to discuss how I can contribute.\n\n"
            "Kind regards"
        )
    approval = await ctx.java.propose_approval(
        "DRAFT_APPLICATION",
        {"jobId": job_id, "resumeId": str(resolved_resume), "draftText": draft},
    )
    return {
        "status": "proposed",
        "approvalId": approval.get("id"),
        "draftPreview": draft[:MAX_DRAFT_PREVIEW],
    }


async def apply_to_job(
    ctx: ToolContext, job_id: str, resume_id: str | None = None
) -> dict[str, object]:
    """Proposes Java approval APPLY_JOB. NEVER applies directly.
    No blind auto-apply, ever."""
    if not job_id or not str(job_id).strip():
        raise ToolError("jobId is required")
    job_id = str(job_id)
    resolved_resume = await _resolve_ready_resume_id(ctx, resume_id)
    if not resolved_resume:
        raise ToolError(
            "no READY resume found — upload a resume and wait for it to "
            "finish processing before applying"
        )
    tracker_id = await _tracker_id_for_job(ctx, job_id)
    approval = await ctx.java.propose_approval(
        "APPLY_JOB",
        {"jobId": job_id, "resumeId": str(resolved_resume), "trackerId": tracker_id},
    )
    return {"status": "proposed", "approvalId": approval.get("id")}
