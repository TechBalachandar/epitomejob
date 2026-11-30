package com.epitomejob.common.idempotency

import com.epitomejob.common.util.HashUtil
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Outcomes for [IdempotencyService.begin]. */
sealed interface BeginResult {
  /** No row existed: this request owns the key and must execute. */
  data class Owned(
    val record: IdempotencyKey,
  ) : BeginResult

  /** A completed response is stored: replay it, do not execute. */
  data class Completed(
    val record: IdempotencyKey,
  ) : BeginResult

  /** A row exists with no response yet: another request is in flight. */
  data class InFlight(
    val record: IdempotencyKey,
  ) : BeginResult

  /**
   * The key exists but the retry's fingerprint differs (different method,
   * endpoint or body): a client error, never a replay or an execution.
   */
  data class KeyReused(
    val record: IdempotencyKey,
  ) : BeginResult
}

/**
 * Idempotency-Key store (System Design p.5). [begin] is deliberately NOT
 * `@Transactional`: the insert must run in its own transaction (the
 * repository's), so that a unique-constraint violation from losing a
 * race rolls back only the insert and [begin] can re-read the winner's
 * row in a fresh transaction. A service-level transaction would be
 * marked rollback-only by the violation and the re-read could not
 * commit.
 *
 * A key is scoped to its fingerprint — method + normalized endpoint +
 * body hash — not just to (user, key): reusing a key for a different
 * request returns [BeginResult.KeyReused] (409 IDEMPOTENCY_KEY_REUSED)
 * instead of replaying the wrong response or executing twice.
 */
@Service
class IdempotencyService(
  private val keys: IdempotencyKeyRepository,
) {
  private val log = LoggerFactory.getLogger(IdempotencyService::class.java)

  /**
   * Legacy entry point (no body seen): the fingerprint covers POST +
   * [endpoint] + an empty body, so retries through this overload behave
   * exactly as before V12.
   */
  fun begin(
    userId: UUID,
    key: String,
    endpoint: String,
  ): BeginResult = begin(userId, key, endpoint, "POST", null)

  fun begin(
    userId: UUID,
    key: String,
    endpoint: String,
    method: String,
    bodyHash: String?,
  ): BeginResult {
    val fp = fingerprint(method, endpoint, bodyHash)
    val existing = keys.findByUserIdAndIdempotencyKey(userId, key)
    if (existing.isPresent) {
      return classify(existing.get(), fp)
    }
    return try {
      val row =
        IdempotencyKey(userId, key, normalizeEndpoint(endpoint)).apply {
          httpMethod = method.uppercase()
          fingerprint = fp
        }
      BeginResult.Owned(keys.save(row))
    } catch (e: DataIntegrityViolationException) {
      // Lost a race with a concurrent begin: the winner's row is already
      // committed (its insert had to commit for ours to violate the
      // unique index), so re-read it. It cannot be completed yet — the
      // winner stores its response only after executing — unless the
      // winner already finished between our insert attempt and the
      // re-read, in which case classify() replays it.
      val winner = keys.findByUserIdAndIdempotencyKey(userId, key).orElseThrow { e }
      classify(winner, fp)
    }
  }

  /**
   * Same key + same fingerprint: replay if completed, in-flight if not.
   * Same key + different fingerprint: [BeginResult.KeyReused]. A row with
   * a null fingerprint (created before V12) cannot be compared, so it is
   * treated as matching — those rows age out via the nightly purge.
   */
  private fun classify(
    row: IdempotencyKey,
    fp: String,
  ): BeginResult {
    if (row.fingerprint != null && row.fingerprint != fp) {
      return BeginResult.KeyReused(row)
    }
    return if (row.completed) BeginResult.Completed(row) else BeginResult.InFlight(row)
  }

  /** Store a finished response so a retry replays it. 2xx–4xx only: a 5xx
   * is never stored — the client may retry and the request re-executes. */
  @Transactional
  fun complete(
    record: IdempotencyKey,
    status: Int,
    body: String?,
    contentType: String?,
  ) {
    record.responseStatus = status
    record.responseBody = body
    record.contentType = contentType
    record.updatedAt = Instant.now()
    keys.save(record)
  }

  /** Drop the placeholder (5xx, or the handler threw): a retry must
   * re-execute instead of replaying or hitting a stuck in-flight row. */
  @Transactional
  fun discard(record: IdempotencyKey) {
    keys.delete(record)
  }

  /**
   * Retention purge, wired on a nightly schedule (Gate 1): rows older
   * than [RETENTION] are deleted. A stale row can only cause a replay of
   * an old response, never a duplicate execution, so a 7-day window is
   * generous — keys are only ever replayed within minutes of the first
   * attempt — while keeping the table small.
   */
  @Scheduled(cron = "0 0 3 * * *")
  @Transactional
  fun purgeExpiredRows() {
    // @Transactional belongs here, not only on purgeRowsOlderThan: the
    // scheduled call enters through the proxy, but purgeExpiredRows
    // calls purgeRowsOlderThan on `this`, bypassing the proxy — without
    // a transaction on this method the @Modifying delete would fail.
    val deleted = purgeRowsOlderThan(Instant.now().minus(RETENTION))
    if (deleted > 0) {
      log.info("Purged {} idempotency rows older than {}", deleted, RETENTION)
    }
  }

  /** Deletes rows created before [cutoff]; returns the number deleted. */
  @Transactional
  fun purgeRowsOlderThan(cutoff: Instant): Int = keys.deleteByCreatedAtBefore(cutoff)

  companion object {
    /** Stored idempotency rows are retained for 7 days, then purged nightly. */
    val RETENTION: Duration = Duration.ofDays(7)

    /**
     * Canonical request fingerprint: SHA-256 hex of
     * `METHOD + "\n" + normalized endpoint + "\n" + body hash`.
     * [bodyHash] is the SHA-256 hex of the raw request body (see
     * [bodyHash]); a null body hash means an empty body. The endpoint is
     * normalized (trailing slash dropped, except the root) so
     * `/tracker` and `/tracker/` fingerprint identically.
     */
    fun fingerprint(
      method: String,
      endpoint: String,
      bodyHash: String?,
    ): String =
      HashUtil.sha256(
        method.uppercase() + "\n" + normalizeEndpoint(endpoint) + "\n" +
          (bodyHash ?: HashUtil.sha256("")),
      )

    /** SHA-256 hex of raw request-body bytes. */
    fun bodyHash(body: ByteArray): String = HashUtil.sha256(String(body, Charsets.UTF_8))

    fun normalizeEndpoint(endpoint: String): String {
      val trimmed = endpoint.trim()
      if (trimmed.length > 1 && trimmed.endsWith("/")) return trimmed.dropLast(1)
      return trimmed.ifEmpty { "/" }
    }
  }
}
