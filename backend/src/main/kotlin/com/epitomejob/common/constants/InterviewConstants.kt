package com.epitomejob.common.constants

/**
 * Mock interviews (M8, W2 contract §5) constants: rubric + verbatim feedback templates.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Interview] re-exports them one-for-one
 * so every existing `AppConstants.Interview.*` reference keeps compiling
 * unchanged. The `List` constant is `@JvmField` so Java callers keep
 * reading it as a static field.
 */
object InterviewConstants {
  const val STATUS_IN_PROGRESS = "IN_PROGRESS"
  const val STATUS_COMPLETED = "COMPLETED"
  const val MAX_SCORE = 10
  const val OVERALL_SCALE = 100
  const val FEEDBACK_THRESHOLD_LOW = 5
  const val FEEDBACK_THRESHOLD_HIGH = 8

  /** Feedback lines are stored as one TEXT column, newline-separated. */
  const val FEEDBACK_SEPARATOR = "\n"

  @JvmField
  val STAR_WORDS: List<String> =
    listOf(
      "situation",
      "task",
      "action",
      "result",
      "outcome",
      "learned",
    )
  const val FEEDBACK_STRUCTURE_MISS =
    "Add structure: walk through Situation → Task → Action → Result."
  const val FEEDBACK_RELEVANCE_MISS_PREFIX =
    "Tie your answer to the question: mention "
  const val FEEDBACK_SPECIFICITY_MISS =
    "Add a concrete number or outcome (e.g. users impacted, latency reduced)."
  const val FEEDBACK_CONCISENESS_MISS =
    "Aim for 40–200 words — shorter and sharper."
  const val FEEDBACK_STRUCTURE_GOOD = "Clear structure — easy to follow."
  const val FEEDBACK_RELEVANCE_GOOD = "Strongly relevant to the question."
  const val FEEDBACK_SPECIFICITY_GOOD = "Concrete examples with numbers — nice."
  const val FEEDBACK_CONCISENESS_GOOD = "Well-paced answer."
  const val FEEDBACK_GENERIC =
    "Good start — add one concrete example and tighten the structure."
}
