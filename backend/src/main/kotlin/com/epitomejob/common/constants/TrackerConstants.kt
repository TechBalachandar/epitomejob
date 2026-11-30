package com.epitomejob.common.constants

/**
 * Tracker (M9, W2) constants: application-pipeline statuses.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Tracker] re-exports them one-for-one
 * so every existing `AppConstants.Tracker.*` reference keeps compiling
 * unchanged.
 */
object TrackerConstants {
  const val STATUS_SAVED = "SAVED"
  const val STATUS_APPLIED = "APPLIED"
  const val STATUS_INTERVIEW = "INTERVIEW"
  const val STATUS_OFFER = "OFFER"
  const val STATUS_REJECTED = "REJECTED"
}
