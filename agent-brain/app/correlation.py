"""Correlation IDs for agent-brain logs (Gate 3).

The Gate 1 request id (``X-Request-Id`` header, or the ``requestId`` body
field, or a server-generated UUID — see ``app.main._resolve_request_id``)
is the correlation id end to end: gateway -> backend -> agent-brain ->
Temporal workflow id (``coach-<userId>-<requestId>``). This module
carries it in a :class:`contextvars.ContextVar` and injects it into every
log record emitted on the /chat path as ``record.request_id`` — no new
observability infrastructure, no new framework, just the stdlib logging
setup that already exists.

Why the filter sits on the ``app.main`` logger: CPython only consults a
logger's *own* filters for records that logger creates, so a filter on
the root logger alone would never touch records from ``app.main`` (the
logger that emits the /chat + Temporal-path logs). The filter is attached
there (and to the root logger, for records the root logger itself
creates). The key /chat log lines ALSO carry ``request_id=...`` in the
message text, so the id is visible in the default uvicorn console
format, which does not print record attributes.

Scope note: the id is available in ``app.main`` (the HTTP layer) and in
``_run_via_temporal`` (the workflow caller). It is NOT threaded into the
Temporal workflow itself — ``CoachChatInput`` carries no request id, and
changing the workflow input contract is out of scope for this item. The
workflow id in the logs (``coach-<userId>-<requestId>``) is the join key
to the workflow-side logs.
"""

from __future__ import annotations

import logging
from contextvars import ContextVar, Token

REQUEST_ID_HEADER = "X-Request-Id"

request_id_ctx: ContextVar[str | None] = ContextVar("epitomejob_request_id", default=None)


def get_request_id() -> str | None:
    """The correlation id for the current request, if one is set."""
    return request_id_ctx.get()


def set_request_id(request_id: str) -> Token[str | None]:
    """Set the correlation id for the current request.

    Returns a token the caller must pass to :func:`reset_request_id`
    (typically in a ``finally``) so the id never leaks into a later
    request sharing the context.
    """
    return request_id_ctx.set(request_id)


def reset_request_id(token: Token[str | None]) -> None:
    """Restore the correlation id that was current before :func:`set_request_id`."""
    request_id_ctx.reset(token)


class RequestIdLogFilter(logging.Filter):
    """Inject the current correlation id into every log record as
    ``record.request_id`` (``"-"`` when no request is in scope)."""

    def filter(self, record: logging.LogRecord) -> bool:
        record.request_id = request_id_ctx.get() or "-"
        return True


def install_request_id_logging() -> None:
    """Attach :class:`RequestIdLogFilter` to the loggers that emit /chat
    records. Idempotent: safe to call on every import."""
    for name in ("app.main", ""):  # "" is the root logger
        logger = logging.getLogger(name)
        if not any(isinstance(f, RequestIdLogFilter) for f in logger.filters):
            logger.addFilter(RequestIdLogFilter())
