package com.epitomejob.matching.service

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.exception.ResumeNotReadyException
import com.epitomejob.common.util.SecurityUtil
import com.epitomejob.job.dto.JobDto
import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import com.epitomejob.matching.dto.MatchDto
import com.epitomejob.matching.dto.MatchReasonDto
import com.epitomejob.profile.model.Profile
import com.epitomejob.profile.repository.ProfileRepository
import com.epitomejob.resume.model.Resume
import com.epitomejob.resume.repository.ResumeRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.util.Optional
import java.util.UUID

/**
 * Deterministic job matching (W2 contract §4). Total 100: skills 50,
 * location 10, work type 10, salary 15, sponsorship 15.
 *
 * Candidate text = latest READY resume parsedText (else "") + profile
 * headline + profile summary + profile skills, normalized (lowercase,
 * collapsed whitespace). With a resumeId (W6 contract §2c) THAT resume's
 * parsedText is used instead of the latest READY one. A job skill matches
 * if its normalized full string
 * is a substring of the candidate text, or its first whitespace-separated
 * token is.
 */
@Service
class MatchingService(
  private val jobs: JobRepository,
  private val profiles: ProfileRepository,
  private val resumes: ResumeRepository,
  // Nullable so the cache can stay off (tests, or a deployment without
  // Redis): matchesForMe() then behaves exactly as before this change.
  private val matchCache: MatchScoreCache? = null,
) {
  @Transactional(readOnly = true)
  fun matchesForMe(resumeId: UUID?): List<MatchDto> {
    val userId = SecurityUtil.currentUserId()
    val loader = { computeMatches(userId, resumeId) }
    return matchCache?.matchesForMe(userId, resumeId, loader) ?: loader()
  }

  /** Full recompute. Uncached path — also the cache loader. */
  private fun computeMatches(
    userId: UUID,
    resumeId: UUID?,
  ): List<MatchDto> {
    val candidate = loadCandidate(userId, resumeId)
    return jobs
      .findAll()
      .map { score(it, candidate) }
      .sortedByDescending { it.score }
      .take(AppConstants.Matching.MAX_RESULTS)
  }

  @Transactional(readOnly = true)
  fun matchForJob(
    jobId: UUID,
    resumeId: UUID?,
  ): MatchDto {
    val userId = SecurityUtil.currentUserId()
    val job =
      jobs
        .findById(jobId)
        .orElseThrow {
          ResponseStatusException(HttpStatus.NOT_FOUND, AppConstants.Errors.JOB_NOT_FOUND)
        }
    return score(job, loadCandidate(userId, resumeId))
  }

  /** Scores one job. Package-visible so unit tests can drive it directly. */
  internal fun score(
    job: Job,
    candidate: Candidate,
  ): MatchDto {
    val reasons = ArrayList<MatchReasonDto>()
    val gaps = ArrayList<String>()
    val total =
      MatchScorer.scoreSkills(job, candidate, reasons, gaps) +
        MatchScorer.scoreLocation(job, candidate, reasons, gaps) +
        MatchScorer.scoreWorkType(job, candidate, reasons, gaps) +
        MatchScorer.scoreSalary(job, candidate, reasons, gaps) +
        MatchScorer.scoreSponsorship(job, reasons, gaps)
    return MatchDto(JobDto.from(job), total, reasons, gaps, candidate.source)
  }

  /**
   * Loads the candidate for a user (W6 contract §2c). With [resumeId]
   * null the latest READY resume is used (unchanged behaviour); with a
   * resumeId THAT resume is used — not found or not owned is a 404, not
   * READY is a 400 `RESUME_NOT_READY`. Package-visible so unit tests
   * can drive it directly, like [score].
   */
  internal fun loadCandidate(
    userId: UUID,
    resumeId: UUID?,
  ): Candidate {
    val profile: Optional<Profile> = profiles.findByUserId(userId)
    val resume: Optional<Resume>
    if (resumeId != null) {
      val chosen =
        resumes
          .findById(resumeId)
          .filter { it.userId == userId }
          .orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, AppConstants.Errors.RESUME_NOT_FOUND)
          }
      if (AppConstants.Resume.STATUS_READY != chosen.status) {
        throw ResumeNotReadyException()
      }
      resume = Optional.of(chosen)
    } else {
      resume =
        resumes
          .findByUserIdOrderByCreatedAtDesc(userId)
          .firstOrNull { AppConstants.Resume.STATUS_READY == it.status }
          .let { Optional.ofNullable(it) }
    }
    val resumeText = resume.map { it.parsedText }.orElse("")
    val source =
      if (resume.isPresent) {
        AppConstants.Matching.SOURCE_RESUME
      } else {
        AppConstants.Matching.SOURCE_PROFILE
      }
    val text =
      MatchScorer.normalize(resumeText) + " " +
        MatchScorer.normalize(profile.map { it.headline }.orElse(null)) + " " +
        MatchScorer.normalize(profile.map { it.summary }.orElse(null)) + " " +
        MatchScorer.normalize(profile.map { p -> p.skills.joinToString(" ") }.orElse(null))
    return Candidate(profile.orElse(null), MatchScorer.normalize(text), source)
  }

  /** The candidate's normalized text, profile (nullable), and match source. */
  data class Candidate(
    val profile: Profile?,
    val text: String,
    val source: String,
  )
}
