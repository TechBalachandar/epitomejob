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
 */
@Entity
@Table(name = "idempotency_keys", schema = "common")
class IdempotencyKey(
  @field:Column(nullable = false)
  var userId: UUID,

  @field:Column(nullable = false, length = 255)
  var idempotencyKey: String,

  @field:Column(nullable = false, length = 128)
  var endpoint: String
) {
  @field:Id
  var id: UUID = UUID.randomUUID()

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
