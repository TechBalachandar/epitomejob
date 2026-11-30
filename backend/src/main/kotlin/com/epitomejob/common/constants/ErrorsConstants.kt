package com.epitomejob.common.constants

/**
 * User-facing error messages (never include internals).
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Errors] re-exports them one-for-one
 * so every existing `AppConstants.Errors.*` reference keeps compiling
 * unchanged.
 */
object ErrorsConstants {
  const val EMAIL_ALREADY_REGISTERED = "Email already registered"
  const val PASSWORD_TOO_SHORT = "Password must be at least 8 characters"
  const val INVALID_CREDENTIALS = "Invalid credentials"
  const val INVALID_REFRESH_TOKEN = "Invalid refresh token"
  const val APPROVAL_NOT_FOUND = "Approval not found"
  const val INVALID_APPROVAL_PAYLOAD = "Approval payload is not valid JSON"
  const val NOTIFICATION_NOT_FOUND = "Notification not found"
  const val APPROVAL_EXPIRED = "Approval expired — please re-propose"
  const val NO_FILE_UPLOADED = "No file uploaded"
  const val FILE_TOO_LARGE = "Max 10 MB"
  const val UNSUPPORTED_RESUME_TYPE = "Upload a PDF, DOC, or DOCX file"
  const val NOT_AUTHENTICATED = "Not authenticated"
  const val JOB_NOT_FOUND = "Job not found"
  const val JOB_ID_REQUIRED = "jobId is required"
  const val TRACKER_NOT_FOUND = "Tracker entry not found"
  const val TRACKER_DUPLICATE = "Job already saved in tracker"
  const val INVALID_TRACKER_STATUS = "Invalid tracker status"
  const val INVALID_VISIBILITY = "Invalid visibility"
  const val INVALID_LINKEDIN_URL =
    "LinkedIn URL must start with http:// or https://"
  const val INVALID_WORK_AUTHORIZATION = "Invalid work authorization"
  const val INVALID_RESUME_LABEL = "Label must be 1–80 characters"
  const val INVALID_JOB_SOURCE = "Invalid job source"
  const val INVALID_JOB_SOURCE_URL =
    "Source URL must start with http:// or https://"
  const val SESSION_NOT_FOUND = "Interview session not found"
  const val ANSWER_EMPTY = "Answer must not be empty"
  const val QUESTION_NOT_IN_SESSION = "Question is not part of this session"
  const val INTERNAL_ERROR_MESSAGE = "Something went wrong."
  const val INTERNAL_ERROR_CODE = "INTERNAL_ERROR"
  const val VALIDATION_FAILED_CODE = "VALIDATION_FAILED"
  const val AGENT_UNAVAILABLE_CODE = "AGENT_UNAVAILABLE"
  const val AGENT_UNAVAILABLE_MESSAGE = "Coach agent is not reachable"
  const val RESUME_NOT_FOUND = "Resume not found"
  const val RESUME_NOT_READY_CODE = "RESUME_NOT_READY"
  const val RESUME_NOT_READY = "Resume text is not ready yet"
  const val IDEMPOTENCY_IN_FLIGHT_CODE = "IDEMPOTENCY_IN_FLIGHT"
  const val IDEMPOTENCY_IN_FLIGHT =
    "A request with this Idempotency-Key is already in progress"
  const val IDEMPOTENCY_KEY_REUSED_CODE = "IDEMPOTENCY_KEY_REUSED"
  const val IDEMPOTENCY_KEY_REUSED =
    "This Idempotency-Key was already used with a different request"
  const val BILLING_NOT_ENABLED = "Billing is not enabled"
  const val PLAN_NOT_FOUND = "Plan not found"
  const val ALREADY_ENTITLED_CODE = "ALREADY_ENTITLED"
  const val ALREADY_ENTITLED = "You already have an active entitlement for this plan"
  const val BILLING_NOT_CONFIGURED_CODE = "BILLING_NOT_CONFIGURED"
  const val BILLING_NOT_CONFIGURED_MESSAGE =
    "Billing is not connected yet — no payment is taken."
  const val BILLING_UNKNOWN_SESSION = "Unknown checkout session"
  const val BILLING_BAD_SIGNATURE = "Invalid webhook signature"
  const val BILLING_INVALID_WEBHOOK = "Invalid webhook payload"
  const val BILLING_PROVIDER_ERROR = "Billing provider error — please try again"
}
