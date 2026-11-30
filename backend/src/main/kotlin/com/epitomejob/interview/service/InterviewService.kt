package com.epitomejob.interview.service

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.util.SecurityUtil
import com.epitomejob.interview.dto.AnswerDto
import com.epitomejob.interview.dto.QuestionDto
import com.epitomejob.interview.dto.SessionDto
import com.epitomejob.interview.model.Answer
import com.epitomejob.interview.model.InterviewSession
import com.epitomejob.interview.model.Question
import com.epitomejob.interview.repository.AnswerRepository
import com.epitomejob.interview.repository.InterviewSessionRepository
import com.epitomejob.interview.repository.QuestionRepository
import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import com.epitomejob.notification.service.NotificationService
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.UUID

/**
 * Mock interviews (M8, W2 contract §5). Deterministic rubric heuristics —
 * the exact formulas live in [InterviewRubric].
 * A session is COMPLETED once every question for the job's role has an
 * answer; posting an answer again REPLACES the previous one (re-scored).
 */
@Service
class InterviewService(
  private val questions: QuestionRepository,
  private val sessions: InterviewSessionRepository,
  private val answers: AnswerRepository,
  private val jobs: JobRepository,
  private val notifications: NotificationService,
) {
  @Transactional(readOnly = true)
  fun questionsForJob(jobId: UUID): List<QuestionDto> {
    val job = findJob(jobId)
    return roleQuestions(job.role).map { QuestionDto.from(it) }
  }

  /** Always creates a new session — retakes are allowed. */
  @Transactional
  fun createSession(jobId: UUID): SessionDto {
    val job = findJob(jobId)
    val roleQuestions = roleQuestions(job.role)
    val session = sessions.save(InterviewSession(SecurityUtil.currentUserId(), jobId))
    notifications.create(
      SecurityUtil.currentUserId(),
      AppConstants.Notification.TYPE_INTERVIEW_CREATED,
      AppConstants.Notification.INTERVIEW_TITLE,
      String.format(
        AppConstants.Notification.INTERVIEW_BODY_FORMAT,
        job.title,
        roleQuestions.size,
      ),
      AppConstants.Notification.LINK_INTERVIEWS,
    )
    return SessionDto.from(session, job, roleQuestions, emptyList())
  }

  @Transactional
  fun submitAnswer(
    sessionId: UUID,
    questionId: UUID,
    answerText: String?,
  ): AnswerDto {
    val session = findOwnedSession(sessionId)
    if (answerText == null || answerText.isBlank()) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, AppConstants.Errors.ANSWER_EMPTY)
    }
    val job = findJob(session.jobId)
    val roleQuestions = roleQuestions(job.role)
    val question =
      roleQuestions.firstOrNull { it.id == questionId }
        ?: throw ResponseStatusException(
          HttpStatus.BAD_REQUEST,
          AppConstants.Errors.QUESTION_NOT_IN_SESSION,
        )
    val keywords = if (question.keywords.isEmpty()) job.skills else question.keywords
    val scores =
      InterviewRubric.RubricScores(
        structure = InterviewRubric.scoreStructure(answerText),
        relevance = InterviewRubric.scoreRelevance(answerText, keywords),
        specificity = InterviewRubric.scoreSpecificity(answerText, job.skills),
        conciseness = InterviewRubric.scoreConciseness(answerText),
      )
    val overall = InterviewRubric.overallScore(scores)
    val feedback = InterviewRubric.buildFeedback(answerText, keywords, scores)

    val answer =
      answers
        .findBySessionIdAndQuestionId(sessionId, questionId)
        .orElseGet {
          Answer(
            sessionId,
            questionId,
            answerText,
            scores.structure,
            scores.relevance,
            scores.specificity,
            scores.conciseness,
            overall,
            feedback,
          )
        }
    answer.answerText = answerText
    answer.structure = scores.structure
    answer.relevance = scores.relevance
    answer.specificity = scores.specificity
    answer.conciseness = scores.conciseness
    answer.overallScore = overall
    answer.feedback = feedback
    val saved = answers.save(answer)

    maybeComplete(session, roleQuestions)
    return AnswerDto.from(saved, question.text)
  }

  @Transactional(readOnly = true)
  fun listMine(): List<SessionDto> {
    val userId = SecurityUtil.currentUserId()
    return sessions.findByUserIdOrderByCreatedAtDesc(userId).map { toDto(it) }
  }

  @Transactional(readOnly = true)
  fun getSession(id: UUID): SessionDto = toDto(findOwnedSession(id))

  private fun toDto(session: InterviewSession): SessionDto {
    val job = findJob(session.jobId)
    val roleQuestions = roleQuestions(job.role)
    return SessionDto.from(session, job, roleQuestions, answers.findBySessionId(session.id))
  }

  private fun maybeComplete(
    session: InterviewSession,
    roleQuestions: List<Question>,
  ) {
    if (AppConstants.Interview.STATUS_COMPLETED == session.status || roleQuestions.isEmpty()) {
      return
    }
    val answered = mutableSetOf<UUID>()
    answers.findBySessionId(session.id).forEach { answered.add(it.questionId) }
    val allAnswered = roleQuestions.all { answered.contains(it.id) }
    if (allAnswered) {
      session.status = AppConstants.Interview.STATUS_COMPLETED
      if (session.completedAt == null) {
        session.completedAt = Instant.now()
      }
      sessions.save(session)
    }
  }

  /** Questions for a role; falls back to General when the role has none. */
  internal fun roleQuestions(role: String): List<Question> {
    val found = questions.findByRoleOrderBySortOrderAsc(role)
    if (found.isEmpty() && AppConstants.Job.ROLE_GENERAL != role) {
      return questions.findByRoleOrderBySortOrderAsc(AppConstants.Job.ROLE_GENERAL)
    }
    return found
  }

  private fun findOwnedSession(id: UUID): InterviewSession {
    val userId = SecurityUtil.currentUserId()
    return sessions
      .findById(id)
      .filter { it.userId == userId }
      .orElseThrow {
        ResponseStatusException(HttpStatus.NOT_FOUND, AppConstants.Errors.SESSION_NOT_FOUND)
      }
  }

  private fun findJob(jobId: UUID): Job =
    jobs
      .findById(jobId)
      .orElseThrow {
        ResponseStatusException(HttpStatus.NOT_FOUND, AppConstants.Errors.JOB_NOT_FOUND)
      }
}
