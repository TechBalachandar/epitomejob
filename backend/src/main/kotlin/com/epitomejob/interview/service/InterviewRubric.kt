package com.epitomejob.interview.service

import com.epitomejob.common.constants.AppConstants

/**
 * The deterministic interview rubric (M8, W2 contract §5). Kept apart
 * from [InterviewService] so the service stays a thin orchestration layer
 * (sessions, answers, notifications) and the scoring formulas — the exact
 * contract — live in one place, unit-testable without any repository.
 */
object InterviewRubric {
  /** The four dimension scores for one answer. */
  data class RubricScores(
    val structure: Int,
    val relevance: Int,
    val specificity: Int,
    val conciseness: Int,
  )

  // ---- Rubric constants (contract §5, exact formulas) ----

  /** STAR word present. */
  private const val STRUCTURE_STAR_POINTS = 3

  /** Words needed for the length points. */
  private const val STRUCTURE_MIN_WORDS = 40

  /** Points for reaching [STRUCTURE_MIN_WORDS]. */
  private const val STRUCTURE_LENGTH_POINTS = 3

  /** Sentences needed for the sentence points. */
  private const val STRUCTURE_MIN_SENTENCES = 2

  /** Points for reaching [STRUCTURE_MIN_SENTENCES]. */
  private const val STRUCTURE_SENTENCE_POINTS = 2

  /** Top of the "ideal length" word range. */
  private const val STRUCTURE_IDEAL_MAX_WORDS = 250

  /** Points for being inside the ideal length range. */
  private const val STRUCTURE_RANGE_POINTS = 2

  /** A digit anywhere in the answer. */
  private const val SPECIFICITY_DIGIT_POINTS = 4

  /** A job-skill token present. */
  private const val SPECIFICITY_SKILL_POINTS = 3

  /** Words needed for the specificity length points. */
  private const val SPECIFICITY_MIN_WORDS = 60

  /** Points for reaching [SPECIFICITY_MIN_WORDS]. */
  private const val SPECIFICITY_WORD_POINTS = 3

  /** Conciseness "ideal" band: 40–200 words scores the max. */
  private const val CONCISENESS_IDEAL_MIN_WORDS = 40
  private const val CONCISENESS_IDEAL_MAX_WORDS = 200

  /** Conciseness "partial" bands: 20–39 or 201–300 words. */
  private const val CONCISENESS_PARTIAL_MIN_WORDS = 20
  private const val CONCISENESS_PARTIAL_MAX_WORDS = 300

  /** Points for a "partial" band answer. */
  private const val CONCISENESS_PARTIAL_POINTS = 7

  /** Points for an answer outside every band. */
  private const val CONCISENESS_LOW_POINTS = 4

  /** How many missing keywords a relevance miss line names at most. */
  private const val FEEDBACK_MAX_MISSING_KEYWORDS = 2

  /** The rubric has four dimensions; the overall score is their mean. */
  private const val DIMENSION_COUNT = 4

  /** STAR word 3 + >=40 words 3 + >=2 sentences 2 + 40–250 words 2, capped at 10. */
  fun scoreStructure(answerText: String): Int {
    val words = wordCount(answerText)
    val sentences = sentenceCount(answerText)
    val normalized = normalize(answerText)
    var score = 0
    if (AppConstants.Interview.STAR_WORDS.any { normalized.contains(it) }) {
      score += STRUCTURE_STAR_POINTS
    }
    if (words >= STRUCTURE_MIN_WORDS) {
      score += STRUCTURE_LENGTH_POINTS
    }
    if (sentences >= STRUCTURE_MIN_SENTENCES) {
      score += STRUCTURE_SENTENCE_POINTS
    }
    if (words >= STRUCTURE_MIN_WORDS && words <= STRUCTURE_IDEAL_MAX_WORDS) {
      score += STRUCTURE_RANGE_POINTS
    }
    return minOf(AppConstants.Interview.MAX_SCORE, score)
  }

  /** round(10 * matched keywords / total keywords). */
  fun scoreRelevance(
    answerText: String,
    keywords: List<String>?,
  ): Int {
    if (keywords == null || keywords.isEmpty()) {
      return 0
    }
    val normalized = normalize(answerText)
    val matched = keywords.count { normalize(it).isNotEmpty() && normalized.contains(normalize(it)) }
    return Math.round(AppConstants.Interview.MAX_SCORE * matched.toDouble() / keywords.size).toInt()
  }

  /** Digit 4 + any job-skill token 3 + >=60 words 3, capped at 10. */
  fun scoreSpecificity(
    answerText: String,
    jobSkills: List<String>?,
  ): Int {
    val words = wordCount(answerText)
    val normalized = normalize(answerText)
    var score = 0
    if (answerText.any { it.isDigit() }) {
      score += SPECIFICITY_DIGIT_POINTS
    }
    if (jobSkills != null &&
      jobSkills
        .flatMap { skill -> normalize(skill).split(AppConstants.Matching.WHITESPACE_REGEX.toRegex()) }
        .filter { it.isNotEmpty() }
        .any { normalized.contains(it) }
    ) {
      score += SPECIFICITY_SKILL_POINTS
    }
    if (words >= SPECIFICITY_MIN_WORDS) {
      score += SPECIFICITY_WORD_POINTS
    }
    return minOf(AppConstants.Interview.MAX_SCORE, score)
  }

  /** 10 for 40–200 words, 7 for 20–39 or 201–300, else 4. */
  fun scoreConciseness(answerText: String): Int {
    val words = wordCount(answerText)
    return when {
      words in CONCISENESS_IDEAL_MIN_WORDS..CONCISENESS_IDEAL_MAX_WORDS -> {
        AppConstants.Interview.MAX_SCORE
      }

      words in CONCISENESS_PARTIAL_MIN_WORDS..<CONCISENESS_IDEAL_MIN_WORDS ||
        words in (CONCISENESS_IDEAL_MAX_WORDS + 1)..CONCISENESS_PARTIAL_MAX_WORDS -> {
        CONCISENESS_PARTIAL_POINTS
      }

      else -> {
        CONCISENESS_LOW_POINTS
      }
    }
  }

  /** round(10 * mean of the four dimension scores). */
  fun overallScore(scores: RubricScores): Int =
    Math
      .round(
        AppConstants.Interview.OVERALL_SCALE *
          (scores.structure + scores.relevance + scores.specificity + scores.conciseness) /
          DIMENSION_COUNT.toDouble() /
          AppConstants.Interview.MAX_SCORE.toDouble(),
      ).toInt()

  /**
   * Feedback, in order: one miss line per dimension below 5, then one line
   * for the strongest dimension (>= 8) or the generic line when none is >= 8.
   * Templates are verbatim from contract §5.
   */
  fun buildFeedback(
    answerText: String,
    keywords: List<String>?,
    scores: RubricScores,
  ): List<String> {
    val feedback = mutableListOf<String>()
    if (scores.structure < AppConstants.Interview.FEEDBACK_THRESHOLD_LOW) {
      feedback.add(AppConstants.Interview.FEEDBACK_STRUCTURE_MISS)
    }
    if (scores.relevance < AppConstants.Interview.FEEDBACK_THRESHOLD_LOW) {
      val missing = missingKeywords(answerText, keywords)
      feedback.add(
        AppConstants.Interview.FEEDBACK_RELEVANCE_MISS_PREFIX +
          missing.subList(0, minOf(FEEDBACK_MAX_MISSING_KEYWORDS, missing.size)).joinToString(", ") + ".",
      )
    }
    if (scores.specificity < AppConstants.Interview.FEEDBACK_THRESHOLD_LOW) {
      feedback.add(AppConstants.Interview.FEEDBACK_SPECIFICITY_MISS)
    }
    if (scores.conciseness < AppConstants.Interview.FEEDBACK_THRESHOLD_LOW) {
      feedback.add(AppConstants.Interview.FEEDBACK_CONCISENESS_MISS)
    }
    val positives =
      arrayOf(
        AppConstants.Interview.FEEDBACK_STRUCTURE_GOOD,
        AppConstants.Interview.FEEDBACK_RELEVANCE_GOOD,
        AppConstants.Interview.FEEDBACK_SPECIFICITY_GOOD,
        AppConstants.Interview.FEEDBACK_CONCISENESS_GOOD,
      )
    val dimensionScores =
      intArrayOf(scores.structure, scores.relevance, scores.specificity, scores.conciseness)
    val bestIndex =
      dimensionScores
        .indices
        .filter { dimensionScores[it] >= AppConstants.Interview.FEEDBACK_THRESHOLD_HIGH }
        .maxByOrNull { dimensionScores[it] }
    feedback.add(if (bestIndex != null) positives[bestIndex] else AppConstants.Interview.FEEDBACK_GENERIC)
    return feedback
  }

  private fun missingKeywords(
    answerText: String,
    keywords: List<String>?,
  ): List<String> {
    if (keywords == null || keywords.isEmpty()) {
      return emptyList()
    }
    val normalized = normalize(answerText)
    return keywords.filter { normalize(it).isNotEmpty() && !normalized.contains(normalize(it)) }
  }

  internal fun wordCount(text: String?): Int {
    if (text == null || text.isBlank()) {
      return 0
    }
    return text.trim().split(AppConstants.Matching.WHITESPACE_REGEX.toRegex()).size
  }

  /** Count of [.!?] boundaries; at least 1 when the text is non-empty. */
  internal fun sentenceCount(text: String?): Int {
    if (text == null || text.isEmpty()) {
      return 0
    }
    return maxOf(1, text.count { it == '.' || it == '!' || it == '?' })
  }

  private fun normalize(value: String?): String {
    if (value == null) {
      return ""
    }
    return value.lowercase().replace(AppConstants.Matching.WHITESPACE_REGEX.toRegex(), " ").trim()
  }
}
