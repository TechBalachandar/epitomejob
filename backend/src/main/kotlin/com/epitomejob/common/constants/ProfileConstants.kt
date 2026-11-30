package com.epitomejob.common.constants

/**
 * Profile completeness (M3) constants: each filled field is worth 20 points.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Profile] re-exports them one-for-one
 * so every existing `AppConstants.Profile.*` reference keeps compiling
 * unchanged. The `List` constant is `@JvmField` so Java callers keep
 * reading it as a static field.
 */
object ProfileConstants {
  const val COMPLETENESS_POINTS_PER_FIELD = 20
  const val DEFAULT_CURRENCY = "USD"
  const val DEFAULT_VISIBILITY = "PRIVATE"
  const val VISIBILITY_PUBLIC = "PUBLIC"
  const val VISIBILITY_PRIVATE = "PRIVATE"

  /** LinkedIn URL (W6 contract §2e): max 300 chars, must start with http(s). */
  const val MAX_LINKEDIN_URL_LENGTH = 300

  /** Work authorisation values (W6 contract §2e). */
  const val WORK_AUTH_US_CITIZEN = "US_CITIZEN"
  const val WORK_AUTH_GREEN_CARD = "GREEN_CARD"
  const val WORK_AUTH_EAD = "EAD"
  const val WORK_AUTH_H1B = "H1B"
  const val WORK_AUTH_OTHER = "OTHER"

  @JvmField
  val WORK_AUTHORIZATIONS: List<String> =
    listOf(
      WORK_AUTH_US_CITIZEN,
      WORK_AUTH_GREEN_CARD,
      WORK_AUTH_EAD,
      WORK_AUTH_H1B,
      WORK_AUTH_OTHER,
    )
}
