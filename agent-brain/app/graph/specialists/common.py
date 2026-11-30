"""Shared helpers for the six specialist nodes (see ``app.graph.specialists``).

Everything in here is used by two or more specialists: the per-turn
``SpecialistContext``, the ``CoachState`` readers, the citation builder,
the latest-READY-resume lookup and the best-effort RAG grounding.
Specialist-specific helpers live with their specialist.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import cast

from app import coach_tools as mcp_tools  # Phase 5B: was `app.mcp.tools`
from app.coach_tools import ToolContext  # Phase 5B: was `app.mcp.tools`
from app.graph.state import Citation, CoachState
from app.java_client import JavaClient
from app.llm import OllamaClient
from app.rag.store import RagStore

logger = logging.getLogger(__name__)

FALLBACK_SUFFIX = "Note: the local model was unreachable, so this answer used rules only."


@dataclass
class SpecialistContext:
    java: JavaClient
    store: RagStore | None
    llm: OllamaClient
    token: str
    user_id: str

    def tools(self) -> ToolContext:
        return ToolContext(java=self.java, store=self.store, llm=self.llm, token=self.token, user_id=self.user_id)


def _message(state: CoachState) -> str:
    messages = state.get("messages") or []
    return str(messages[-1].get("content", "")) if messages else ""


def _used(state: CoachState, name: str) -> list[str]:
    used = list(state.get("specialists_used") or [])
    if name not in used:
        used.append(name)
    return used


def _to_citations(chunks: list[dict[str, object]]) -> list[Citation]:
    out: list[Citation] = []
    for c in chunks:
        raw_score = c.get("score", 0.0)
        score = float(raw_score) if isinstance(raw_score, (int, float)) else 0.0
        out.append(
            Citation(
                docId=str(c.get("docId", "")),
                chunk=str(c.get("text", "")),
                score=score,
                source=str(c.get("source", "")),
            )
        )
    return out


async def _latest_resume_id(ctx: SpecialistContext) -> str | None:
    try:
        resumes = await ctx.java.list_resumes()
    except Exception as exc:
        logger.warning("list_resumes failed: %s", exc)
        return None
    if not resumes:
        return None
    # F11: READY only — a PROCESSING/FAILED resume is never a substitute.
    ready = [r for r in resumes if str(r.get("status", "")).upper() == "READY"]
    if not ready:
        return None
    chosen = ready[0]
    return str(chosen.get("id")) if chosen.get("id") else None


async def _rag_citations(tools: ToolContext, message: str) -> list[Citation]:
    """Best-effort RAG grounding for a specialist reply (empty on any failure)."""
    try:
        result = await mcp_tools.ask_docs(tools, message, top_k=5)
        return _to_citations(cast("list[dict[str, object]]", result.get("chunks", [])))
    except Exception as exc:
        logger.warning("ask_docs failed: %s", exc)
        return []
