package com.epitomejob.common.constants

/**
 * Approval gate (M7) constants: statuses and expiry.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Approval] re-exports them one-for-one
 * so every existing `AppConstants.Approval.*` reference keeps compiling
 * unchanged.
 */
object ApprovalConstants {
  const val STATUS_PENDING = "PENDING"
  const val STATUS_APPROVED = "APPROVED"
  const val STATUS_REJECTED = "REJECTED"

  /** Mark-as-applied action (W2 contract §6, Option A rename of APPLY_JOB):
   approving it only marks the tracker entry APPLIED — it does NOT apply
   for the job. ApprovalService flips the tracker entry to APPLIED in the
   same transaction as the status change (F6), so the update survives
   the browser closing. */
  const val ACTION_MARK_AS_APPLIED = "MARK_AS_APPLIED"

  /** Profile-update action (W3 contract §3): executed by the web on approval via PUT /profiles/me. */
  const val ACTION_UPDATE_PROFILE = "UPDATE_PROFILE"

  /** Draft-application action (W3 contract §3): the draft text lives in the payload; approval is the audit record. */
  const val ACTION_DRAFT_APPLICATION = "DRAFT_APPLICATION"

  /** Approvals expire 24h after they are proposed (signed, idempotent). */
  const val EXPIRY_HOURS = 24L
  const val SSE_EVENT_PENDING = "pending"
  const val SSE_TIMEOUT_MS = 60_000L
}
