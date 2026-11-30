"""Temporal worker entrypoint (contract §7).

Run from ``agent-brain/``:
    python -m app.temporal.worker
Connects to the Temporal dev server (``TEMPORAL_ADDRESS``, default
``localhost:7233``) and serves ``CoachWorkflow`` on task queue ``coach-queue``.
"""

from __future__ import annotations

import asyncio
import logging

from temporalio.client import Client
from temporalio.worker import Worker

from app.config import settings
from app.temporal.activities import index_resume_if_needed, run_supervisor_graph
from app.temporal.workflows import CoachWorkflow

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)


async def main() -> None:
    # The vault key is mandatory (no plaintext mode): fail loudly here,
    # before connecting to Temporal, when TOKEN_VAULT_KEY is absent or
    # invalid. Schema maintenance below stays best-effort — the worker
    # still starts when Postgres is down and vault ops fail at call time.
    from app.temporal.token_vault import validate_vault_key

    validate_vault_key()

    # Apply the agent-brain schema once at startup (vault + chat-request
    # tables) and purge expired/stale rows; best-effort — the worker
    # still starts when Postgres is down and vault ops fail at call time.
    from app.db_schema import run_startup_maintenance

    try:
        await asyncio.to_thread(run_startup_maintenance)
    except Exception:  # best-effort; logged inside
        logger.warning("temporal worker startup maintenance failed", exc_info=True)
    client = await Client.connect(settings.temporal_address)
    worker = Worker(
        client,
        task_queue="coach-queue",
        workflows=[CoachWorkflow],
        activities=[run_supervisor_graph, index_resume_if_needed],
    )
    logger.info("Temporal worker listening on task queue 'coach-queue' (%s)", settings.temporal_address)
    await worker.run()


if __name__ == "__main__":
    asyncio.run(main())
