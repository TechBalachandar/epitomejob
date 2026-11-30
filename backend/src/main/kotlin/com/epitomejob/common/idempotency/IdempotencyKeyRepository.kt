package com.epitomejob.common.idempotency

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.Optional
import java.util.UUID

interface IdempotencyKeyRepository : JpaRepository<IdempotencyKey, UUID> {
  fun findByUserIdAndIdempotencyKey(
    userId: UUID,
    idempotencyKey: String,
  ): Optional<IdempotencyKey>

  /**
   * Retention purge (Gate 1): delete rows created before [cutoff].
   * Returns the number of rows deleted. Called by the nightly scheduled
   * purge in [IdempotencyService]; never deletes in-flight rows created
   * after the cutoff.
   */
  @Modifying
  @Query("DELETE FROM IdempotencyKey k WHERE k.createdAt < :cutoff")
  fun deleteByCreatedAtBefore(cutoff: Instant): Int
}
