package com.epitomejob.approval.repository

import com.epitomejob.approval.model.Approval
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface ApprovalRepository : JpaRepository<Approval, UUID> {
  fun findByUserIdAndStatusOrderByExpiresAtAsc(
    userId: UUID,
    status: String,
  ): List<Approval>

  /**
   * Atomically claims the PENDING → decided transition (Gate 1): the
   * UPDATE only matches a row still PENDING, so of two concurrent
   * decides exactly one claims it (returns 1); the loser gets 0 and
   * must re-read the already-decided record instead of executing.
   * A bulk update — it bypasses the persistence context, so the caller
   * sets the same status/decidedAt on its managed entity afterwards.
   * If the caller's transaction rolls back (execution failed), the claim
   * rolls back with it and the approval stays PENDING (retryable).
   */
  @Modifying
  @Query(
    "UPDATE Approval a SET a.status = :status, a.decidedAt = :decidedAt " +
      "WHERE a.id = :id AND a.status = 'PENDING'",
  )
  fun claimPending(
    id: UUID,
    status: String,
    decidedAt: Instant,
  ): Int
}
