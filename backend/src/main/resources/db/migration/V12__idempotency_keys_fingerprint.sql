-- V12 — Idempotency fingerprint + retention (Gate 1, CTO review P1).
-- A key is scoped to its request fingerprint (HTTP method + normalized
-- endpoint + body hash), not just to (user, key): reusing a key for a
-- different request is a 409 IDEMPOTENCY_KEY_REUSED, never a replay of
-- the wrong response. Uniqueness stays on (user_id, idempotency_key) so
-- a reuse is detectable (the service re-reads the row and compares
-- fingerprints) instead of silently creating a second row.
-- Rows created before V12 have a NULL fingerprint (they predate
-- fingerprinting) and are treated as matching any fingerprint; they age
-- out via the nightly purge (rows older than 7 days), which the
-- IdempotencyService @Scheduled purge now actually runs.
ALTER TABLE common.idempotency_keys
  ADD COLUMN http_method VARCHAR(10) NOT NULL DEFAULT 'POST',
  ADD COLUMN fingerprint VARCHAR(64);
CREATE INDEX idx_idempotency_created ON common.idempotency_keys (created_at);
