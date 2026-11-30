package com.epitomejob.common.constants

/**
 * Matching (M6, W2 contract §4) constants: deterministic weights, total 100.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Matching] re-exports them one-for-one
 * so every existing `AppConstants.Matching.*` reference keeps compiling
 * unchanged.
 */
object MatchingConstants {
  const val SKILLS_MAX = 50
  const val LOCATION_MAX = 10
  const val WORK_TYPE_MAX = 10
  const val WORK_TYPE_PARTIAL = 5
  const val SALARY_MAX = 15
  const val SALARY_PARTIAL = 7
  const val SPONSORSHIP_MAX = 15
  const val MAX_RESULTS = 20
  const val SOURCE_RESUME = "RESUME"
  const val SOURCE_PROFILE = "PROFILE"
  const val WHITESPACE_REGEX = "\\s+"
  const val LOCATION_REMOTE = "Remote"
  const val WORK_TYPE_NOT_SET_REASON = "Work type not set — partial credit"
  const val SALARY_NOT_SET_REASON = "Salary preference not set — partial credit"
  const val LOCATION_MATCH_REASON = "Location match"
  const val WORK_TYPE_MATCH_REASON = "Work type match"
  const val SALARY_MEETS_REASON = "Salary meets your minimum"
  const val SALARY_OVERLAP_REASON = "Salary ranges overlap"
  const val SPONSORSHIP_REASON = "H-1B sponsorship"
}
