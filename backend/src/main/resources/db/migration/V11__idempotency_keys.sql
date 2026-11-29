-- V11 — Idempotency keys (System Design p.5). One row per (user, key):
-- a creation POST retried with the same Idempotency-Key replays the
-- stored response instead of executing twice (double charges, duplicate
-- tracker entries). A row with a NULL response_status is a request still
-- in flight; a concurrent retry gets 409 IDEMPOTENCY_IN_FLIGHT.
-- Rows are small and short-lived (a key is only ever replayed within
-- minutes of the first attempt); no retention job is wired yet — a
-- nightly cleanup of rows older than 7 days is a follow-up, not a
-- correctness requirement, because a stale row can only cause a replay
-- of an old response, never a duplicate execution.
CREATE SCHEMA IF NOT EXISTS common;
CREATE TABLE common.idempotency_keys (
  id UUID PRIMARY KEY,
  user_id UUID NOT NULL,
  idempotency_key VARCHAR(255) NOT NULL,
  endpoint VARCHAR(128) NOT NULL,
  response_status INT,
  response_body TEXT,
  content_type VARCHAR(128),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uq_idempotency_user_key UNIQUE (user_id, idempotency_key)
);
CREATE INDEX idx_idempotency_user_created ON common.idempotency_keys (user_id, created_at DESC);
