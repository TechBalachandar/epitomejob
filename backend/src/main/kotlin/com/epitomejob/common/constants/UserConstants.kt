package com.epitomejob.common.constants

/**
 * Identity constants: user lifecycle.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.User] re-exports them one-for-one
 * so every existing `AppConstants.User.*` reference keeps compiling
 * unchanged.
 */
object UserConstants {
  const val STATUS_ACTIVE = "ACTIVE"
  const val MIN_PASSWORD_LENGTH = 8
}
