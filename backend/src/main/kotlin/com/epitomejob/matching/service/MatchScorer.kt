package com.epitomejob.matching.service

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.job.model.Job
import com.epitomejob.matching.dto.MatchReasonDto
import com.epitomejob.matching.service.MatchingService.Candidate
import com.epitomejob.profile.model.Profile

/**
 * The deterministic scoring formulas (W2 contract §4). Total 100:
 * skills 50, location 10, work type 10, salary 15, sponsorship 15.
 * Kept apart from [MatchingService] so the service stays a thin
 * orchestration layer (repositories, cache, candidate loading) and the
 * scoring — the exact contract — lives in one place, unit-testable
 * without any repository.
 */
object MatchScorer {
  /** Skills: 50 max, round(50 * matched / total). */
  fun scoreSkills(
    job: Job,
    candidate: Candidate,
    reasons: MutableList<MatchReasonDto>,
    gaps: MutableList<String>,
  ): Int {
    val jobSkills = job.skills
    val matched = ArrayList<String>()
    for (skill in jobSkills) {
      if (skillMatches(skill, candidate.text)) {
        matched.add(skill)
      } else {
        gaps.add("Missing skill: $skill")
      }
    }
    val points =
      if (jobSkills.isEmpty()) {
        0
      } else {
        Math.round(AppConstants.Matching.SKILLS_MAX * matched.size.toDouble() / jobSkills.size).toInt()
      }
    if (points > 0) {
      reasons.add(
        MatchReasonDto("Skills: ${matched.joinToString(", ")} (+$points)", points),
      )
    }
    return points
  }

  /** Location: 10 if the job is remote, or locations overlap either way. */
  fun scoreLocation(
    job: Job,
    candidate: Candidate,
    reasons: MutableList<MatchReasonDto>,
    gaps: MutableList<String>,
  ): Int {
    val points =
      if (locationMatches(job, candidate.profile)) {
        AppConstants.Matching.LOCATION_MAX
      } else {
        0
      }
    if (points > 0) {
      reasons.add(reason(AppConstants.Matching.LOCATION_MATCH_REASON, points))
    } else {
      gaps.add("Location: ${job.location}")
    }
    return points
  }

  /** Work type: 10 on exact match, 5 partial when the profile has none set. */
  fun scoreWorkType(
    job: Job,
    candidate: Candidate,
    reasons: MutableList<MatchReasonDto>,
    gaps: MutableList<String>,
  ): Int {
    val profile = candidate.profile
    val points: Int
    if (profile?.workType != null && profile.workType.equals(job.workType, ignoreCase = true)) {
      points = AppConstants.Matching.WORK_TYPE_MAX
      reasons.add(reason(AppConstants.Matching.WORK_TYPE_MATCH_REASON, points))
    } else if (profile == null || profile.workType == null) {
      points = AppConstants.Matching.WORK_TYPE_PARTIAL
      reasons.add(MatchReasonDto(AppConstants.Matching.WORK_TYPE_NOT_SET_REASON, points))
    } else {
      points = 0
      gaps.add("Work type: ${job.workType}")
    }
    return points
  }

  /** Salary: 15 if job min >= profile min; 7 if ranges overlap; 7 neutral if no minimum set. */
  fun scoreSalary(
    job: Job,
    candidate: Candidate,
    reasons: MutableList<MatchReasonDto>,
    gaps: MutableList<String>,
  ): Int {
    val profile = candidate.profile
    val profileMin = profile?.salaryMin
    val profileMax = profile?.salaryMax
    val jobMin = job.salaryMin
    val jobMax = job.salaryMax
    val points: Int
    if (profileMin == null) {
      points = AppConstants.Matching.SALARY_PARTIAL
      reasons.add(MatchReasonDto(AppConstants.Matching.SALARY_NOT_SET_REASON, points))
    } else if (jobMin != null && jobMin >= profileMin) {
      points = AppConstants.Matching.SALARY_MAX
      reasons.add(reason(AppConstants.Matching.SALARY_MEETS_REASON, points))
    } else if (rangesOverlap(job, profileMin, profileMax)) {
      points = AppConstants.Matching.SALARY_PARTIAL
      reasons.add(reason(AppConstants.Matching.SALARY_OVERLAP_REASON, points))
    } else {
      points = 0
      if (jobMax != null && jobMax < profileMin) {
        gaps.add("Salary below your minimum")
      }
    }
    return points
  }

  /** Sponsorship: 15 if the job sponsors H-1B. */
  fun scoreSponsorship(
    job: Job,
    reasons: MutableList<MatchReasonDto>,
    gaps: MutableList<String>,
  ): Int {
    val points = if (job.sponsorsH1b) AppConstants.Matching.SPONSORSHIP_MAX else 0
    if (points > 0) {
      reasons.add(reason(AppConstants.Matching.SPONSORSHIP_REASON, points))
    } else {
      gaps.add("No H-1B sponsorship listed")
    }
    return points
  }

  private fun skillMatches(
    skill: String,
    normalizedCandidate: String,
  ): Boolean {
    val normalizedSkill = normalize(skill)
    if (normalizedSkill.isEmpty()) {
      return false
    }
    val firstToken = normalizedSkill.split(AppConstants.Matching.WHITESPACE_REGEX.toRegex())[0]
    return normalizedCandidate.contains(normalizedSkill) || normalizedCandidate.contains(firstToken)
  }

  private fun locationMatches(
    job: Job,
    profile: Profile?,
  ): Boolean {
    val jobLocation = job.location.lowercase()
    val profileLocation = profile?.location?.lowercase()
    return jobLocation.contains(AppConstants.Matching.LOCATION_REMOTE.lowercase()) ||
      (
        profileLocation != null &&
          (jobLocation.contains(profileLocation) || profileLocation.contains(jobLocation))
      )
  }

  private fun rangesOverlap(
    job: Job,
    profileMin: Int,
    profileMax: Int?,
  ): Boolean {
    val jobMax = job.salaryMax
    val jobMin = job.salaryMin
    if (jobMax == null || jobMax < profileMin) {
      return false
    }
    return profileMax == null || jobMin == null || jobMin <= profileMax
  }

  private fun reason(
    label: String,
    points: Int,
  ): MatchReasonDto = MatchReasonDto("$label (+$points)", points)

  /** Lowercase, collapsed whitespace, trimmed; "" for null. */
  internal fun normalize(value: String?): String {
    if (value == null) {
      return ""
    }
    return value.lowercase().replace(AppConstants.Matching.WHITESPACE_REGEX.toRegex(), " ").trim()
  }
}
