package com.epitomejob.common.constants

/**
 * Single home for every literal that more than one class needs, or that must
 * never drift between two spellings (statuses, claims, headers, messages).
 * Rule: if a string appears in two places, it lives here. Annotation values
 * may reference these constants directly — they are compile-time constants.
 *
 * Split (Gate 3): each feature-owned group now lives in its own file in
 * this package (`HttpConstants`, `SecurityConstants`, `UserConstants`,
 * `ApprovalConstants`, `ResumeConstants`, `ProfileConstants`,
 * `JobConstants`, `MatchingConstants`, `TrackerConstants`,
 * `InterviewConstants`, `NotificationConstants`, `CoachConstants`,
 * `BillingConstants`, `ErrorsConstants`). This object is a thin facade
 * that re-exports them one-for-one under the original `AppConstants.X.Y`
 * names, so no caller changes. The re-exports stay `const val` (a
 * reference to another `const val` is still a compile-time constant),
 * so Java callers keep using `AppConstants.Http.REQUEST_ID_HEADER` etc.
 * unchanged (including in annotations such as `@ConditionalOnProperty` and
 * `@RequestHeader`). The `List` constants stay `@JvmField` so Java callers
 * keep reading them as static fields (`AppConstants.Job.SOURCES.contains(...)`).
 */
object AppConstants {
  /** HTTP / tracing — values in [HttpConstants]. */
  object Http {
    const val REQUEST_ID_HEADER = HttpConstants.REQUEST_ID_HEADER
    const val REQUEST_ID_MDC_KEY = HttpConstants.REQUEST_ID_MDC_KEY
    const val AUTHORIZATION_HEADER = HttpConstants.AUTHORIZATION_HEADER
    const val BEARER_PREFIX = HttpConstants.BEARER_PREFIX
  }

  /** Security: JWT claims, roles, token rules — values in [SecurityConstants]. */
  object Security {
    const val CLAIM_EMAIL = SecurityConstants.CLAIM_EMAIL
    const val CLAIM_ROLE = SecurityConstants.CLAIM_ROLE
    const val CLAIM_TYPE = SecurityConstants.CLAIM_TYPE
    const val TOKEN_TYPE_ACCESS = SecurityConstants.TOKEN_TYPE_ACCESS
    const val TOKEN_TYPE_REFRESH = SecurityConstants.TOKEN_TYPE_REFRESH
    const val ROLE_PREFIX = SecurityConstants.ROLE_PREFIX
    const val MIN_JWT_SECRET_LENGTH = SecurityConstants.MIN_JWT_SECRET_LENGTH
    const val BCRYPT_COST = SecurityConstants.BCRYPT_COST
  }

  /** Identity: user lifecycle — values in [UserConstants]. */
  object User {
    const val STATUS_ACTIVE = UserConstants.STATUS_ACTIVE
    const val MIN_PASSWORD_LENGTH = UserConstants.MIN_PASSWORD_LENGTH
  }

  /** Approval gate (M7): statuses and expiry — values in [ApprovalConstants]. */
  object Approval {
    const val STATUS_PENDING = ApprovalConstants.STATUS_PENDING
    const val STATUS_APPROVED = ApprovalConstants.STATUS_APPROVED
    const val STATUS_REJECTED = ApprovalConstants.STATUS_REJECTED
    const val ACTION_MARK_AS_APPLIED = ApprovalConstants.ACTION_MARK_AS_APPLIED
    const val ACTION_UPDATE_PROFILE = ApprovalConstants.ACTION_UPDATE_PROFILE
    const val ACTION_DRAFT_APPLICATION = ApprovalConstants.ACTION_DRAFT_APPLICATION
    const val EXPIRY_HOURS = ApprovalConstants.EXPIRY_HOURS
    const val SSE_EVENT_PENDING = ApprovalConstants.SSE_EVENT_PENDING
    const val SSE_TIMEOUT_MS = ApprovalConstants.SSE_TIMEOUT_MS
  }

  /** Resume storage (M4) — values in [ResumeConstants]. */
  object Resume {
    const val STATUS_UPLOADED = ResumeConstants.STATUS_UPLOADED
    const val STATUS_READY = ResumeConstants.STATUS_READY
    const val STATUS_FAILED = ResumeConstants.STATUS_FAILED
    const val PDF_EXTENSION = ResumeConstants.PDF_EXTENSION
    const val PDF_CONTENT_TYPE = ResumeConstants.PDF_CONTENT_TYPE
    const val DOC_EXTENSION = ResumeConstants.DOC_EXTENSION
    const val DOC_CONTENT_TYPE = ResumeConstants.DOC_CONTENT_TYPE
    const val DOCX_EXTENSION = ResumeConstants.DOCX_EXTENSION
    const val DOCX_CONTENT_TYPE = ResumeConstants.DOCX_CONTENT_TYPE
    const val MAX_FILE_SIZE_BYTES = ResumeConstants.MAX_FILE_SIZE_BYTES
    const val MAX_PARSED_TEXT_CHARS = ResumeConstants.MAX_PARSED_TEXT_CHARS
    const val MAX_LABEL_LENGTH = ResumeConstants.MAX_LABEL_LENGTH
  }

  /** Profile completeness (M3) — values in [ProfileConstants]. */
  object Profile {
    const val COMPLETENESS_POINTS_PER_FIELD = ProfileConstants.COMPLETENESS_POINTS_PER_FIELD
    const val DEFAULT_CURRENCY = ProfileConstants.DEFAULT_CURRENCY
    const val DEFAULT_VISIBILITY = ProfileConstants.DEFAULT_VISIBILITY
    const val VISIBILITY_PUBLIC = ProfileConstants.VISIBILITY_PUBLIC
    const val VISIBILITY_PRIVATE = ProfileConstants.VISIBILITY_PRIVATE
    const val MAX_LINKEDIN_URL_LENGTH = ProfileConstants.MAX_LINKEDIN_URL_LENGTH
    const val WORK_AUTH_US_CITIZEN = ProfileConstants.WORK_AUTH_US_CITIZEN
    const val WORK_AUTH_GREEN_CARD = ProfileConstants.WORK_AUTH_GREEN_CARD
    const val WORK_AUTH_EAD = ProfileConstants.WORK_AUTH_EAD
    const val WORK_AUTH_H1B = ProfileConstants.WORK_AUTH_H1B
    const val WORK_AUTH_OTHER = ProfileConstants.WORK_AUTH_OTHER

    @JvmField
    val WORK_AUTHORIZATIONS: List<String> = ProfileConstants.WORK_AUTHORIZATIONS
  }

  /** Jobs (M5, W2): roles, work types, search limits — values in [JobConstants]. */
  object Job {
    const val ROLE_BACKEND = JobConstants.ROLE_BACKEND
    const val ROLE_AI = JobConstants.ROLE_AI
    const val ROLE_ANDROID = JobConstants.ROLE_ANDROID
    const val ROLE_PLATFORM = JobConstants.ROLE_PLATFORM
    const val ROLE_ML = JobConstants.ROLE_ML
    const val ROLE_GENERAL = JobConstants.ROLE_GENERAL
    const val WORK_TYPE_REMOTE = JobConstants.WORK_TYPE_REMOTE
    const val WORK_TYPE_HYBRID = JobConstants.WORK_TYPE_HYBRID
    const val WORK_TYPE_ONSITE = JobConstants.WORK_TYPE_ONSITE
    const val DEFAULT_CURRENCY = JobConstants.DEFAULT_CURRENCY
    const val DEFAULT_PAGE_SIZE = JobConstants.DEFAULT_PAGE_SIZE
    const val MAX_PAGE_SIZE = JobConstants.MAX_PAGE_SIZE
    const val SKILLS_SEPARATOR = JobConstants.SKILLS_SEPARATOR
    const val SOURCE_LINKEDIN = JobConstants.SOURCE_LINKEDIN
    const val SOURCE_INDEED = JobConstants.SOURCE_INDEED
    const val SOURCE_MONSTER = JobConstants.SOURCE_MONSTER
    const val SOURCE_NAUKRI = JobConstants.SOURCE_NAUKRI
    const val SOURCE_COMPANY = JobConstants.SOURCE_COMPANY
    const val SOURCE_SEED = JobConstants.SOURCE_SEED
    const val SOURCE_ADZUNA = JobConstants.SOURCE_ADZUNA

    @JvmField
    val SOURCES: List<String> = JobConstants.SOURCES
  }

  /** Matching (M6, W2 contract §4) — values in [MatchingConstants]. */
  object Matching {
    const val SKILLS_MAX = MatchingConstants.SKILLS_MAX
    const val LOCATION_MAX = MatchingConstants.LOCATION_MAX
    const val WORK_TYPE_MAX = MatchingConstants.WORK_TYPE_MAX
    const val WORK_TYPE_PARTIAL = MatchingConstants.WORK_TYPE_PARTIAL
    const val SALARY_MAX = MatchingConstants.SALARY_MAX
    const val SALARY_PARTIAL = MatchingConstants.SALARY_PARTIAL
    const val SPONSORSHIP_MAX = MatchingConstants.SPONSORSHIP_MAX
    const val MAX_RESULTS = MatchingConstants.MAX_RESULTS
    const val SOURCE_RESUME = MatchingConstants.SOURCE_RESUME
    const val SOURCE_PROFILE = MatchingConstants.SOURCE_PROFILE
    const val WHITESPACE_REGEX = MatchingConstants.WHITESPACE_REGEX
    const val LOCATION_REMOTE = MatchingConstants.LOCATION_REMOTE
    const val WORK_TYPE_NOT_SET_REASON = MatchingConstants.WORK_TYPE_NOT_SET_REASON
    const val SALARY_NOT_SET_REASON = MatchingConstants.SALARY_NOT_SET_REASON
    const val LOCATION_MATCH_REASON = MatchingConstants.LOCATION_MATCH_REASON
    const val WORK_TYPE_MATCH_REASON = MatchingConstants.WORK_TYPE_MATCH_REASON
    const val SALARY_MEETS_REASON = MatchingConstants.SALARY_MEETS_REASON
    const val SALARY_OVERLAP_REASON = MatchingConstants.SALARY_OVERLAP_REASON
    const val SPONSORSHIP_REASON = MatchingConstants.SPONSORSHIP_REASON
  }

  /** Tracker (M9, W2): application-pipeline statuses — values in [TrackerConstants]. */
  object Tracker {
    const val STATUS_SAVED = TrackerConstants.STATUS_SAVED
    const val STATUS_APPLIED = TrackerConstants.STATUS_APPLIED
    const val STATUS_INTERVIEW = TrackerConstants.STATUS_INTERVIEW
    const val STATUS_OFFER = TrackerConstants.STATUS_OFFER
    const val STATUS_REJECTED = TrackerConstants.STATUS_REJECTED
  }

  /** Mock interviews (M8, W2 contract §5) — values in [InterviewConstants]. */
  object Interview {
    const val STATUS_IN_PROGRESS = InterviewConstants.STATUS_IN_PROGRESS
    const val STATUS_COMPLETED = InterviewConstants.STATUS_COMPLETED
    const val MAX_SCORE = InterviewConstants.MAX_SCORE
    const val OVERALL_SCALE = InterviewConstants.OVERALL_SCALE
    const val FEEDBACK_THRESHOLD_LOW = InterviewConstants.FEEDBACK_THRESHOLD_LOW
    const val FEEDBACK_THRESHOLD_HIGH = InterviewConstants.FEEDBACK_THRESHOLD_HIGH
    const val FEEDBACK_SEPARATOR = InterviewConstants.FEEDBACK_SEPARATOR

    @JvmField
    val STAR_WORDS: List<String> = InterviewConstants.STAR_WORDS
    const val FEEDBACK_STRUCTURE_MISS = InterviewConstants.FEEDBACK_STRUCTURE_MISS
    const val FEEDBACK_RELEVANCE_MISS_PREFIX = InterviewConstants.FEEDBACK_RELEVANCE_MISS_PREFIX
    const val FEEDBACK_SPECIFICITY_MISS = InterviewConstants.FEEDBACK_SPECIFICITY_MISS
    const val FEEDBACK_CONCISENESS_MISS = InterviewConstants.FEEDBACK_CONCISENESS_MISS
    const val FEEDBACK_STRUCTURE_GOOD = InterviewConstants.FEEDBACK_STRUCTURE_GOOD
    const val FEEDBACK_RELEVANCE_GOOD = InterviewConstants.FEEDBACK_RELEVANCE_GOOD
    const val FEEDBACK_SPECIFICITY_GOOD = InterviewConstants.FEEDBACK_SPECIFICITY_GOOD
    const val FEEDBACK_CONCISENESS_GOOD = InterviewConstants.FEEDBACK_CONCISENESS_GOOD
    const val FEEDBACK_GENERIC = InterviewConstants.FEEDBACK_GENERIC
  }

  /** In-app notifications (M13) — values in [NotificationConstants]. */
  object Notification {
    const val TYPE_APPROVAL_PROPOSED = NotificationConstants.TYPE_APPROVAL_PROPOSED
    const val TYPE_INTERVIEW_CREATED = NotificationConstants.TYPE_INTERVIEW_CREATED
    const val TYPE_TRACKER_CHANGED = NotificationConstants.TYPE_TRACKER_CHANGED
    const val TYPE_CLOCK_WARNING = NotificationConstants.TYPE_CLOCK_WARNING
    const val LINK_APPROVALS = NotificationConstants.LINK_APPROVALS
    const val LINK_INTERVIEWS = NotificationConstants.LINK_INTERVIEWS
    const val LINK_TRACKER = NotificationConstants.LINK_TRACKER
    const val LINK_PROFILE = NotificationConstants.LINK_PROFILE
    const val CLOCK_TOTAL_DAYS = NotificationConstants.CLOCK_TOTAL_DAYS
    const val CLOCK_WARN_14_DAYS = NotificationConstants.CLOCK_WARN_14_DAYS
    const val CLOCK_WARN_7_DAYS = NotificationConstants.CLOCK_WARN_7_DAYS
    const val CLOCK_ID_14 = NotificationConstants.CLOCK_ID_14
    const val CLOCK_ID_7 = NotificationConstants.CLOCK_ID_7
    const val CLOCK_ID_0 = NotificationConstants.CLOCK_ID_0
    const val CLOCK_ID_EXPIRED = NotificationConstants.CLOCK_ID_EXPIRED
    const val APPROVAL_TITLE_PREFIX = NotificationConstants.APPROVAL_TITLE_PREFIX
    const val APPROVAL_BODY = NotificationConstants.APPROVAL_BODY
    const val INTERVIEW_TITLE = NotificationConstants.INTERVIEW_TITLE
    const val INTERVIEW_BODY_FORMAT = NotificationConstants.INTERVIEW_BODY_FORMAT
    const val TRACKER_TITLE = NotificationConstants.TRACKER_TITLE
    const val TRACKER_BODY_FORMAT = NotificationConstants.TRACKER_BODY_FORMAT
    const val CLOCK_TITLE_FORMAT = NotificationConstants.CLOCK_TITLE_FORMAT
    const val CLOCK_TITLE_ONE_DAY = NotificationConstants.CLOCK_TITLE_ONE_DAY
    const val CLOCK_TITLE_LAST_DAY = NotificationConstants.CLOCK_TITLE_LAST_DAY
    const val CLOCK_TITLE_EXPIRED = NotificationConstants.CLOCK_TITLE_EXPIRED
    const val CLOCK_BODY_FORMAT = NotificationConstants.CLOCK_BODY_FORMAT
    const val CLOCK_BODY_LAST_DAY_FORMAT = NotificationConstants.CLOCK_BODY_LAST_DAY_FORMAT
    const val CLOCK_BODY_EXPIRED_FORMAT = NotificationConstants.CLOCK_BODY_EXPIRED_FORMAT
  }

  /** Coach proxy (M7, W3 contract §3): Java → agent-brain — values in [CoachConstants]. */
  object Coach {
    const val CHAT_PATH = CoachConstants.CHAT_PATH
    const val AGENT_BRAIN_READ_TIMEOUT_SECONDS = CoachConstants.AGENT_BRAIN_READ_TIMEOUT_SECONDS
    const val AGENT_BRAIN_CONNECT_TIMEOUT_SECONDS = CoachConstants.AGENT_BRAIN_CONNECT_TIMEOUT_SECONDS
  }

  /** Billing (M14, W4 contract §1) — values in [BillingConstants]. */
  object Billing {
    const val FEATURE_PROVIDER = BillingConstants.FEATURE_PROVIDER
    const val FEATURE_ENABLED = BillingConstants.FEATURE_ENABLED
    const val PROVIDER_STRIPE = BillingConstants.PROVIDER_STRIPE
    const val PROVIDER_FAKE = BillingConstants.PROVIDER_FAKE
    const val PLAN_SPRINT_PASS = BillingConstants.PLAN_SPRINT_PASS
    const val PLAN_LIFETIME = BillingConstants.PLAN_LIFETIME
    const val PLAN_HUMAN_REVIEWED = BillingConstants.PLAN_HUMAN_REVIEWED

    @JvmField
    val SEED_ORDER: List<String> = BillingConstants.SEED_ORDER
    const val SESSION_STATUS_CREATED = BillingConstants.SESSION_STATUS_CREATED
    const val SESSION_STATUS_PAID = BillingConstants.SESSION_STATUS_PAID
    const val SESSION_STATUS_EXPIRED = BillingConstants.SESSION_STATUS_EXPIRED
    const val SESSION_STATUS_CANCELLED = BillingConstants.SESSION_STATUS_CANCELLED
    const val ENTITLEMENT_STATUS_ACTIVE = BillingConstants.ENTITLEMENT_STATUS_ACTIVE
    const val ENTITLEMENT_STATUS_EXPIRED = BillingConstants.ENTITLEMENT_STATUS_EXPIRED
    const val ENTITLEMENT_STATUS_PENDING_MANUAL = BillingConstants.ENTITLEMENT_STATUS_PENDING_MANUAL
    const val ENTITLEMENT_STATUS_NONE = BillingConstants.ENTITLEMENT_STATUS_NONE
    const val WEBHOOK_EVENT_CHECKOUT_COMPLETED = BillingConstants.WEBHOOK_EVENT_CHECKOUT_COMPLETED
    const val STRIPE_EVENT_CHECKOUT_SESSION_COMPLETED = BillingConstants.STRIPE_EVENT_CHECKOUT_SESSION_COMPLETED
    const val STRIPE_SIGNATURE_HEADER = BillingConstants.STRIPE_SIGNATURE_HEADER
    const val FAKE_SESSION_PREFIX = BillingConstants.FAKE_SESSION_PREFIX
    const val SUCCESS_URL_SUFFIX = BillingConstants.SUCCESS_URL_SUFFIX
    const val CANCEL_URL_SUFFIX = BillingConstants.CANCEL_URL_SUFFIX
    const val WEBHOOK_FIELD_TYPE = BillingConstants.WEBHOOK_FIELD_TYPE
    const val WEBHOOK_FIELD_PROVIDER_SESSION_ID = BillingConstants.WEBHOOK_FIELD_PROVIDER_SESSION_ID
    const val WEBHOOK_PAYLOAD_DATA = BillingConstants.WEBHOOK_PAYLOAD_DATA
    const val WEBHOOK_PAYLOAD_OBJECT = BillingConstants.WEBHOOK_PAYLOAD_OBJECT
    const val WEBHOOK_PAYLOAD_ID = BillingConstants.WEBHOOK_PAYLOAD_ID
  }

  /** User-facing error messages (never include internals) — values in [ErrorsConstants]. */
  object Errors {
    const val EMAIL_ALREADY_REGISTERED = ErrorsConstants.EMAIL_ALREADY_REGISTERED
    const val PASSWORD_TOO_SHORT = ErrorsConstants.PASSWORD_TOO_SHORT
    const val INVALID_CREDENTIALS = ErrorsConstants.INVALID_CREDENTIALS
    const val INVALID_REFRESH_TOKEN = ErrorsConstants.INVALID_REFRESH_TOKEN
    const val APPROVAL_NOT_FOUND = ErrorsConstants.APPROVAL_NOT_FOUND
    const val INVALID_APPROVAL_PAYLOAD = ErrorsConstants.INVALID_APPROVAL_PAYLOAD
    const val NOTIFICATION_NOT_FOUND = ErrorsConstants.NOTIFICATION_NOT_FOUND
    const val APPROVAL_EXPIRED = ErrorsConstants.APPROVAL_EXPIRED
    const val NO_FILE_UPLOADED = ErrorsConstants.NO_FILE_UPLOADED
    const val FILE_TOO_LARGE = ErrorsConstants.FILE_TOO_LARGE
    const val UNSUPPORTED_RESUME_TYPE = ErrorsConstants.UNSUPPORTED_RESUME_TYPE
    const val NOT_AUTHENTICATED = ErrorsConstants.NOT_AUTHENTICATED
    const val JOB_NOT_FOUND = ErrorsConstants.JOB_NOT_FOUND
    const val JOB_ID_REQUIRED = ErrorsConstants.JOB_ID_REQUIRED
    const val TRACKER_NOT_FOUND = ErrorsConstants.TRACKER_NOT_FOUND
    const val TRACKER_DUPLICATE = ErrorsConstants.TRACKER_DUPLICATE
    const val INVALID_TRACKER_STATUS = ErrorsConstants.INVALID_TRACKER_STATUS
    const val INVALID_VISIBILITY = ErrorsConstants.INVALID_VISIBILITY
    const val INVALID_LINKEDIN_URL = ErrorsConstants.INVALID_LINKEDIN_URL
    const val INVALID_WORK_AUTHORIZATION = ErrorsConstants.INVALID_WORK_AUTHORIZATION
    const val INVALID_RESUME_LABEL = ErrorsConstants.INVALID_RESUME_LABEL
    const val INVALID_JOB_SOURCE = ErrorsConstants.INVALID_JOB_SOURCE
    const val INVALID_JOB_SOURCE_URL = ErrorsConstants.INVALID_JOB_SOURCE_URL
    const val SESSION_NOT_FOUND = ErrorsConstants.SESSION_NOT_FOUND
    const val ANSWER_EMPTY = ErrorsConstants.ANSWER_EMPTY
    const val QUESTION_NOT_IN_SESSION = ErrorsConstants.QUESTION_NOT_IN_SESSION
    const val INTERNAL_ERROR_MESSAGE = ErrorsConstants.INTERNAL_ERROR_MESSAGE
    const val INTERNAL_ERROR_CODE = ErrorsConstants.INTERNAL_ERROR_CODE
    const val VALIDATION_FAILED_CODE = ErrorsConstants.VALIDATION_FAILED_CODE
    const val AGENT_UNAVAILABLE_CODE = ErrorsConstants.AGENT_UNAVAILABLE_CODE
    const val AGENT_UNAVAILABLE_MESSAGE = ErrorsConstants.AGENT_UNAVAILABLE_MESSAGE
    const val RESUME_NOT_FOUND = ErrorsConstants.RESUME_NOT_FOUND
    const val RESUME_NOT_READY_CODE = ErrorsConstants.RESUME_NOT_READY_CODE
    const val RESUME_NOT_READY = ErrorsConstants.RESUME_NOT_READY
    const val IDEMPOTENCY_IN_FLIGHT_CODE = ErrorsConstants.IDEMPOTENCY_IN_FLIGHT_CODE
    const val IDEMPOTENCY_IN_FLIGHT = ErrorsConstants.IDEMPOTENCY_IN_FLIGHT
    const val IDEMPOTENCY_KEY_REUSED_CODE = ErrorsConstants.IDEMPOTENCY_KEY_REUSED_CODE
    const val IDEMPOTENCY_KEY_REUSED = ErrorsConstants.IDEMPOTENCY_KEY_REUSED
    const val BILLING_NOT_ENABLED = ErrorsConstants.BILLING_NOT_ENABLED
    const val PLAN_NOT_FOUND = ErrorsConstants.PLAN_NOT_FOUND
    const val ALREADY_ENTITLED_CODE = ErrorsConstants.ALREADY_ENTITLED_CODE
    const val ALREADY_ENTITLED = ErrorsConstants.ALREADY_ENTITLED
    const val BILLING_NOT_CONFIGURED_CODE = ErrorsConstants.BILLING_NOT_CONFIGURED_CODE
    const val BILLING_NOT_CONFIGURED_MESSAGE = ErrorsConstants.BILLING_NOT_CONFIGURED_MESSAGE
    const val BILLING_UNKNOWN_SESSION = ErrorsConstants.BILLING_UNKNOWN_SESSION
    const val BILLING_BAD_SIGNATURE = ErrorsConstants.BILLING_BAD_SIGNATURE
    const val BILLING_INVALID_WEBHOOK = ErrorsConstants.BILLING_INVALID_WEBHOOK
    const val BILLING_PROVIDER_ERROR = ErrorsConstants.BILLING_PROVIDER_ERROR
  }
}
