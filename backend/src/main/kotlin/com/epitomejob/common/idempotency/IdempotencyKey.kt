package com.epitomejob.common.idempotency

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * One row per (user, Idempotency-Key). A row with a null [responseStatus]
 * is a request still in flight; once the response is stored the row is
 * the replay source for any retry with the same key (System Design p.5).
 * A row is only replayed when the retry's fingerprint matches: the same
 * key with a different method, endpoint or body is a 409
 * IDEMPOTENCY_KEY_REUSED, never a replay. Rows created before V12 have a
 * null [fingerprint] (they predate fingerprinting) and are treated as
 * matching any fingerprint; they age out via the nightly purge.
 */
@Entity
@Table(name = "idempotency_keys", schema = "common")
class IdempotencyKey(
  @field:Column(nullable = false)
  var userId: UUID,
  @field:Column(nullable = false, length = 255)
  var idempotencyKey: String,
  @field:Column(nullable = false, length = 128)
  var endpoint: String,
) {
  @field:Id
  var id: UUID = UUID.randomUUID()

  /** HTTP method of the first request (normalized endpoint lives in [endpoint]). */
  @field:Column(nullable = false, length = 10)
  var httpMethod: String = "POST"

  /**
   * SHA-256 hex of method + normalized endpoint + body hash (see
   * [IdempotencyService.fingerprint]); null for pre-V12 rows.
   */
  @field:Column(length = 64)
  var fingerprint: String? = null

  /** HTTP status of the completed response; null while in flight. */
  @field:Column
  var responseStatus: Int? = null

  /** Stored response body (JSON); null while in flight. */
  @field:Column(columnDefinition = "TEXT")
  var responseBody: String? = null

  @field:Column(length = 128)
  var contentType: String? = null

  @field:Column(nullable = false)
  var createdAt: Instant = Instant.now()

  @field:Column(nullable = false)
  var updatedAt: Instant = Instant.now()

  val completed: Boolean get() = responseStatus != null
}
