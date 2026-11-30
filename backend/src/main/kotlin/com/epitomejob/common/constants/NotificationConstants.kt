package com.epitomejob.common.constants

/**
 * In-app notifications (M13) constants: types, links, clock-warning bands, wording.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Notification] re-exports them one-for-one
 * so every existing `AppConstants.Notification.*` reference keeps compiling
 * unchanged.
 */
object NotificationConstants {
  const val TYPE_APPROVAL_PROPOSED = "APPROVAL_PROPOSED"
  const val TYPE_INTERVIEW_CREATED = "INTERVIEW_CREATED"
  const val TYPE_TRACKER_CHANGED = "TRACKER_CHANGED"
  const val TYPE_CLOCK_WARNING = "CLOCK_WARNING"
  const val LINK_APPROVALS = "/approvals"
  const val LINK_INTERVIEWS = "/interviews"
  const val LINK_TRACKER = "/tracker"
  const val LINK_PROFILE = "/profile"

  /** H-1B grace period length, in days (mirrors the W5 web clock). */
  const val CLOCK_TOTAL_DAYS = 60
  const val CLOCK_WARN_14_DAYS = 14
  const val CLOCK_WARN_7_DAYS = 7
  const val CLOCK_ID_14 = "clock-14"
  const val CLOCK_ID_7 = "clock-7"
  const val CLOCK_ID_0 = "clock-0"
  const val CLOCK_ID_EXPIRED = "clock-expired"
  const val APPROVAL_TITLE_PREFIX = "Approval proposed: "
  const val APPROVAL_BODY =
    "Review it in your approvals inbox to approve or reject it."
  const val INTERVIEW_TITLE = "Mock interview started"
  const val INTERVIEW_BODY_FORMAT =
    "Your mock interview for %s is ready — %d questions."
  const val TRACKER_TITLE = "Application updated"
  const val TRACKER_BODY_FORMAT = "%s moved to %s."
  const val CLOCK_TITLE_FORMAT = "H-1B clock: %d days left"
  const val CLOCK_TITLE_ONE_DAY = "H-1B clock: 1 day left"
  const val CLOCK_TITLE_LAST_DAY = "H-1B clock: last day"
  const val CLOCK_TITLE_EXPIRED = "H-1B grace period ended"
  const val CLOCK_BODY_FORMAT = "Your 60-day grace period ends on %s."
  const val CLOCK_BODY_LAST_DAY_FORMAT =
    "Your 60-day grace period ends today (%s)."
  const val CLOCK_BODY_EXPIRED_FORMAT =
    "Your 60-day grace period ended on %s."
}
