package com.epitomejob.common.idempotency

import org.springframework.data.jpa.repository.JpaRepository
import java.util.Optional
import java.util.UUID

interface IdempotencyKeyRepository : JpaRepository<IdempotencyKey, UUID> {
  fun findByUserIdAndIdempotencyKey(userId: UUID, idempotencyKey: String): Optional<IdempotencyKey>
}
