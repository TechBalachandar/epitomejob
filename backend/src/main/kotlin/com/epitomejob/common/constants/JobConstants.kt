package com.epitomejob.common.constants

/**
 * Jobs (M5, W2) constants: roles, work types, search limits.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Job] re-exports them one-for-one
 * so every existing `AppConstants.Job.*` reference keeps compiling
 * unchanged. The `List` constant is `@JvmField` so Java callers keep
 * reading it as a static field (`AppConstants.Job.SOURCES.contains(...)`).
 */
object JobConstants {
  const val ROLE_BACKEND = "Backend"
  const val ROLE_AI = "AI"
  const val ROLE_ANDROID = "Android"
  const val ROLE_PLATFORM = "Platform"
  const val ROLE_ML = "ML"
  const val ROLE_GENERAL = "General"
  const val WORK_TYPE_REMOTE = "Remote"
  const val WORK_TYPE_HYBRID = "Hybrid"
  const val WORK_TYPE_ONSITE = "Onsite"
  const val DEFAULT_CURRENCY = "USD"
  const val DEFAULT_PAGE_SIZE = 20
  const val MAX_PAGE_SIZE = 50

  /** Skills / keywords are stored as one TEXT column, comma-separated. */
  const val SKILLS_SEPARATOR = ","

  /** Job sources (W6 contract §2d): where the posting was aggregated from. */
  const val SOURCE_LINKEDIN = "LINKEDIN"
  const val SOURCE_INDEED = "INDEED"
  const val SOURCE_MONSTER = "MONSTER"
  const val SOURCE_NAUKRI = "NAUKRI"
  const val SOURCE_COMPANY = "COMPANY"
  const val SOURCE_SEED = "SEED"

  /** Live Adzuna API feed (replaces the W2 stub). Uppercase like the other
   * sources; Job.setSource validates against SOURCES, and the source
   * filter is case-insensitive. */
  const val SOURCE_ADZUNA = "ADZUNA"

  @JvmField
  val SOURCES: List<String> =
    listOf(
      SOURCE_LINKEDIN,
      SOURCE_INDEED,
      SOURCE_MONSTER,
      SOURCE_NAUKRI,
      SOURCE_COMPANY,
      SOURCE_SEED,
      SOURCE_ADZUNA,
    )
}
