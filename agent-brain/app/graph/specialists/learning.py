"""The ``learning`` specialist — CURATOR ONLY: returns links from a static
curated list (the same sources as the W0 learning page) matched to the
requested topic. No course library, no generated course content.
"""

from __future__ import annotations

from app.graph.state import CoachState

from .common import SpecialistContext, _message, _rag_citations, _used

# Static curated learning sources (W0 learning page). Topic -> links.
CURATED_LEARNING: list[dict[str, str]] = [
    {
        "topic": "python",
        "title": "freeCodeCamp — Scientific Computing with Python",
        "url": "https://www.freecodecamp.org/learn/scientific-computing-with-python/",
    },
    {
        "topic": "python",
        "title": "Kaggle Learn — Python",
        "url": "https://www.kaggle.com/learn/python",
    },
    {
        "topic": "ai",
        "title": "freeCodeCamp — Machine Learning with Python",
        "url": "https://www.freecodecamp.org/learn/machine-learning-with-python/",
    },
    {
        "topic": "ai",
        "title": "Kaggle Learn — Intro to Machine Learning",
        "url": "https://www.kaggle.com/learn/intro-to-machine-learning",
    },
    {
        "topic": "java",
        "title": "freeCodeCamp — Java Programming",
        "url": "https://www.freecodecamp.org/learn/java/",
    },
    {
        "topic": "sql",
        "title": "Kaggle Learn — Intro to SQL",
        "url": "https://www.kaggle.com/learn/intro-to-sql",
    },
    {
        "topic": "langgraph",
        "title": "LangChain Academy — Introduction to LangGraph (free, 55 lessons, ~6 hours)",
        "url": "https://academy.langchain.com/courses/intro-to-langgraph",
    },
    {
        "topic": "langgraph",
        "title": "LangGraph — official documentation",
        "url": "https://docs.langchain.com/langgraph/",
    },
    {
        "topic": "general",
        "title": "Coursera — audit any course for free (choose Audit at enrolment)",
        "url": "https://www.coursera.org/",
    },
    {
        "topic": "general",
        "title": "freeCodeCamp — full free curriculum",
        "url": "https://www.freecodecamp.org/",
    },
]

_TOPIC_LABELS = {
    "langgraph": "LangGraph",
    "python": "Python",
    "ai": "AI",
    "java": "Java",
    "sql": "SQL",
    "general": "general topics",
}


async def learning_specialist(state: CoachState, ctx: SpecialistContext) -> CoachState:
    """CURATOR ONLY: static curated links matched to the requested topic."""
    message = _message(state).lower()
    # LangGraph is checked first: "a Python course for LangGraph" must not
    # fall through to the generic python topic.
    topic = "general"
    if "langgraph" in message:
        topic = "langgraph"
    else:
        for key in ("python", "ai", "java", "sql"):
            if key in message or (key == "ai" and ("machine learning" in message or "llm" in message)):
                topic = key
                break
    links = [link for link in CURATED_LEARNING if link["topic"] == topic] or [
        link for link in CURATED_LEARNING if link["topic"] == "general"
    ]
    lines = [
        (
            f"Here are free resources matched to {_TOPIC_LABELS.get(topic, topic)} "
            "(curated list — I do not generate course content):"
        )
    ]
    for link in links:
        lines.append(f"- {link['title']}: {link['url']}")
    if topic == "langgraph":
        # The LangGraph course assumes intermediate Python — include the
        # Python foundations as well.
        lines.append("LangGraph needs solid Python first, so here are the Python foundations too:")
        for link in CURATED_LEARNING:
            if link["topic"] == "python":
                lines.append(f"- {link['title']}: {link['url']}")
    return CoachState(
        reply_draft="\n".join(lines),
        citations=await _rag_citations(ctx.tools(), message),
        actions=list(state.get("actions") or []),
        specialists_used=_used(state, "learning"),
        next="respond",
    )
