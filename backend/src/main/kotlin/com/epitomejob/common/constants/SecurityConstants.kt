package com.epitomejob.common.constants

/**
 * Security constants: JWT claims, roles, token rules.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Security] re-exports them one-for-one
 * so every existing `AppConstants.Security.*` reference keeps compiling
 * unchanged.
 */
object SecurityConstants {
  const val CLAIM_EMAIL = "email"
  const val CLAIM_ROLE = "role"
  const val CLAIM_TYPE = "type"
  const val TOKEN_TYPE_ACCESS = "access"
  const val TOKEN_TYPE_REFRESH = "refresh"
  const val ROLE_PREFIX = "ROLE_"
  const val MIN_JWT_SECRET_LENGTH = 32
  const val BCRYPT_COST = 12
}
