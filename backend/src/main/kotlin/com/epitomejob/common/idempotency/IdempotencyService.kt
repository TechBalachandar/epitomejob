package com.epitomejob.common.idempotency

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/** Outcomes for [IdempotencyService.begin]. */
sealed interface BeginResult {
  /** No row existed: this request owns the key and must execute. */
  data class Owned(val record: IdempotencyKey) : BeginResult

  /** A completed response is stored: replay it, do not execute. */
  data class Completed(val record: IdempotencyKey) : BeginResult

  /** A row exists with no response yet: another request is in flight. */
  data class InFlight(val record: IdempotencyKey) : BeginResult
}

/**
 * Idempotency-Key store (System Design p.5). [begin] is deliberately NOT
 * `@Transactional`: the insert must run in its own transaction (the
 * repository's), so that a unique-constraint violation from losing a
 * race rolls back only the insert and [begin] can re-read the winner's
 * row in a fresh transaction. A service-level transaction would be
 * marked rollback-only by the violation and the re-read could not
 * commit.
 */
@Service
class IdempotencyService(private val keys: IdempotencyKeyRepository) {

  fun begin(userId: UUID, key: String, endpoint: String): BeginResult {
    val existing = keys.findByUserIdAndIdempotencyKey(userId, key)
    if (existing.isPresent) {
      val row = existing.get()
      return if (row.completed) BeginResult.Completed(row) else BeginResult.InFlight(row)
    }
    return try {
      BeginResult.Owned(keys.save(IdempotencyKey(userId, key, endpoint)))
    } catch (e: DataIntegrityViolationException) {
      // Lost a race with a concurrent begin: the winner's row is already
      // committed (its insert had to commit for ours to violate the
      // unique index), so re-read it. It cannot be completed yet — the
      // winner stores its response only after executing.
      val winner = keys.findByUserIdAndIdempotencyKey(userId, key).orElseThrow { e }
      if (winner.completed) BeginResult.Completed(winner) else BeginResult.InFlight(winner)
    }
  }

  /** Store a finished response so a retry replays it. 2xx–4xx only: a 5xx
   * is never stored — the client may retry and the request re-executes. */
  @Transactional
  fun complete(record: IdempotencyKey, status: Int, body: String?, contentType: String?) {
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
}
