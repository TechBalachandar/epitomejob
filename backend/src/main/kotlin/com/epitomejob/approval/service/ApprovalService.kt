package com.epitomejob.approval.service

import com.epitomejob.approval.model.Approval
import com.epitomejob.approval.repository.ApprovalRepository
import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.util.HashUtil
import com.epitomejob.common.util.SecurityUtil
import com.epitomejob.notification.service.NotificationService
import com.epitomejob.tracker.service.TrackerService
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class ApprovalService(
  private val approvals: ApprovalRepository,
  private val notifications: NotificationService,
  private val tracker: TrackerService,
  private val mapper: ObjectMapper
) {

  /** Creates a pending approval. The write it proposes does NOT execute here — only after approve(). */
  @Transactional
  fun propose(action: String, payload: String): Approval {
    val userId = SecurityUtil.currentUserId()
    val token = UUID.randomUUID().toString()
    val approval = Approval(
      userId, action, payload, HashUtil.sha256(token),
      Instant.now().plus(AppConstants.Approval.EXPIRY_HOURS, ChronoUnit.HOURS)
    )
    val saved = approvals.save(approval)
    notifications.create(
      userId, AppConstants.Notification.TYPE_APPROVAL_PROPOSED,
      AppConstants.Notification.APPROVAL_TITLE_PREFIX + label(action),
      AppConstants.Notification.APPROVAL_BODY,
      AppConstants.Notification.LINK_APPROVALS
    )
    return saved
  }

  /** Idempotent: approving twice executes once — the second call returns the same record. */
  @Transactional
  fun decide(id: UUID, approve: Boolean): Approval {
    val userId = SecurityUtil.currentUserId()
    val approval = approvals.findById(id)
      .filter { it.userId == userId }
      .orElseThrow {
        ResponseStatusException(HttpStatus.NOT_FOUND, AppConstants.Errors.APPROVAL_NOT_FOUND)
      }
    if (AppConstants.Approval.STATUS_PENDING != approval.status) {
      return approval // already decided — do not re-execute
    }
    if (approval.expiresAt.isBefore(Instant.now())) {
      throw ResponseStatusException(HttpStatus.GONE, AppConstants.Errors.APPROVAL_EXPIRED)
    }
    approval.status = if (approve) AppConstants.Approval.STATUS_APPROVED
      else AppConstants.Approval.STATUS_REJECTED
    approval.decidedAt = Instant.now()
    // F6: an approved APPLY_JOB executes server-side, in this same
    // transaction, so the approval and the tracker update commit or roll
    // back together. If execution throws, the approval stays PENDING and
    // can be approved again (retryable); the browser is never required
    // to complete the action. Rejects and other actions execute nothing.
    if (approve && AppConstants.Approval.ACTION_APPLY_JOB == approval.action) {
      executeApplyJob(approval)
    }
    return approvals.save(approval)
  }

  /**
   * Parses the APPLY_JOB payload ({jobId, resumeId?, trackerId?}) and flips
   * the tracker entry to APPLIED via TrackerService. The Coach includes
   * trackerId when the job is already tracked; when it is absent the entry
   * is found (or created) from jobId, so the update never depends on the
   * payload carrying trackerId. A malformed payload is a 400 — the
   * transaction rolls back and the approval stays PENDING.
   */
  private fun executeApplyJob(approval: Approval) {
    val node = try {
      mapper.readTree(approval.payload)
    } catch (e: JsonProcessingException) {
      throw ResponseStatusException(
        HttpStatus.BAD_REQUEST, AppConstants.Errors.INVALID_APPROVAL_PAYLOAD
      )
    }
    val trackerId = parseUuid(node.path("trackerId").asText(null))
    val jobId = parseUuid(node.path("jobId").asText(null))
    val resumeId = parseUuid(node.path("resumeId").asText(null))
    if (trackerId == null && jobId == null) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, AppConstants.Errors.JOB_ID_REQUIRED)
    }
    tracker.markApplied(jobId, resumeId, trackerId)
  }

  /** Parses a UUID field, tolerating a missing, blank or malformed value. */
  private fun parseUuid(value: String?): UUID? {
    if (value.isNullOrBlank()) return null
    return try {
      UUID.fromString(value)
    } catch (e: IllegalArgumentException) {
      null
    }
  }

  @Transactional(readOnly = true)
  fun pendingMine(): List<Approval> {
    return approvals.findByUserIdAndStatusOrderByExpiresAtAsc(
      SecurityUtil.currentUserId(), AppConstants.Approval.STATUS_PENDING
    )
  }

  /** Human label for an approval action; unknown actions use the action string itself. */
  private fun label(action: String): String = when (action) {
    AppConstants.Approval.ACTION_APPLY_JOB -> "Apply for a job"
    AppConstants.Approval.ACTION_UPDATE_PROFILE -> "Update your profile"
    AppConstants.Approval.ACTION_DRAFT_APPLICATION -> "Draft application"
    else -> action
  }
}
