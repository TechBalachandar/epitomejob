package com.epitomejob.interview.service

import com.epitomejob.interview.model.Answer
import com.epitomejob.interview.model.InterviewSession
import com.epitomejob.interview.model.Question
import com.epitomejob.interview.repository.AnswerRepository
import com.epitomejob.interview.repository.InterviewSessionRepository
import com.epitomejob.interview.repository.QuestionRepository
import com.epitomejob.interview.service.InterviewRubric.RubricScores
import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import com.epitomejob.notification.service.NotificationService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class InterviewServiceTest {
  companion object {
    private val USER_ID: UUID = UUID.randomUUID()
    private val JOB_ID: UUID = UUID.randomUUID()
    private val SESSION_ID: UUID = UUID.randomUUID()
  }

  @Mock
  private lateinit var questions: QuestionRepository

  @Mock
  private lateinit var sessions: InterviewSessionRepository

  @Mock
  private lateinit var answers: AnswerRepository

  @Mock
  private lateinit var jobs: JobRepository

  @Mock
  private lateinit var notifications: NotificationService

  @AfterEach
  fun clearContext() {
    SecurityContextHolder.clearContext()
  }

  private fun authenticate() {
    SecurityContextHolder.getContext().authentication =
      UsernamePasswordAuthenticationToken(USER_ID.toString(), null, emptyList())
  }

  private fun service(): InterviewService = InterviewService(questions, sessions, answers, jobs, notifications)

  private fun job(): Job =
    Job(
      "Senior Software Engineer, Backend (Java)",
      "Northwind Health Systems",
      "Reston, VA",
      "Hybrid",
      145000,
      175000,
      true,
      listOf("Java 21", "Spring Boot", "Kafka"),
      "Backend APIs.",
      "Backend",
      Instant.parse("2026-11-10T09:00:00Z"),
    )

  private fun question(n: Int): Question =
    Question("Backend", "Technical", "Question $n", listOf("java", "kafka", "spring"), n)

  /** n words of filler, optionally ending with a period. */
  private fun words(n: Int): String = "word ".repeat(maxOf(0, n)).trim()

  @Test
  fun createSessionCreatesInterviewCreatedNotification() {
    authenticate()
    whenever(jobs.findById(JOB_ID)).thenReturn(Optional.of(job()))
    whenever(questions.findByRoleOrderBySortOrderAsc("Backend"))
      .thenReturn(listOf(question(1), question(2)))
    whenever(sessions.save(any())).thenAnswer { inv -> inv.getArgument<InterviewSession>(0) }

    val dto = service().createSession(JOB_ID)

    assertEquals("Senior Software Engineer, Backend (Java)", dto.jobTitle)
    verify(notifications).create(
      eq(USER_ID),
      eq("INTERVIEW_CREATED"),
      eq("Mock interview started"),
      eq(
        "Your mock interview for Senior Software Engineer, Backend (Java)" +
          " is ready — 2 questions.",
      ),
      eq("/interviews"),
    )
  }

  @Test
  fun structureScoresStarWordsLengthAndSentences() {
    // STAR words + 49 words + 2 sentences + in 40-250 range = 3+3+2+2 = 10.
    val answer = "Situation task action result. Second sentence here. " + words(42)
    assertEquals(10, InterviewRubric.scoreStructure(answer))
    assertEquals(0, InterviewRubric.scoreStructure("short"))
  }

  @Test
  fun relevanceIsKeywordHitRate() {
    assertEquals(
      7,
      InterviewRubric.scoreRelevance(
        "I used java and kafka daily.",
        listOf("java", "kafka", "azure"),
      ),
    )
    assertEquals(0, InterviewRubric.scoreRelevance("nothing relevant here", listOf("java", "kafka")))
    assertEquals(0, InterviewRubric.scoreRelevance("anything", listOf()))
  }

  @Test
  fun specificityNeedsDigitSkillTokenAndLength() {
    val rich = "We cut latency by 40 percent for 10000 users using kafka. " + words(55)
    assertEquals(10, InterviewRubric.scoreSpecificity(rich, listOf("Kafka")))
    assertEquals(0, InterviewRubric.scoreSpecificity("short answer", listOf("Kafka")))
    assertEquals(4, InterviewRubric.scoreSpecificity("we served 5 users", listOf("Kafka")))
  }

  @Test
  fun concisenessBands() {
    assertEquals(4, InterviewRubric.scoreConciseness(words(10)))
    assertEquals(7, InterviewRubric.scoreConciseness(words(30)))
    assertEquals(10, InterviewRubric.scoreConciseness(words(100)))
    assertEquals(7, InterviewRubric.scoreConciseness(words(250)))
    assertEquals(4, InterviewRubric.scoreConciseness(words(400)))
  }

  @Test
  fun overallIsMeanScaledTo100() {
    assertEquals(100, InterviewRubric.overallScore(RubricScores(10, 10, 10, 10)))
    assertEquals(75, InterviewRubric.overallScore(RubricScores(7, 8, 6, 9)))
    assertEquals(0, InterviewRubric.overallScore(RubricScores(0, 0, 0, 0)))
  }

  @Test
  fun feedbackUsesVerbatimMissLinesThenPositive() {
    val feedback = InterviewRubric.buildFeedback("short", listOf("java", "kafka"), RubricScores(0, 0, 0, 4))
    assertEquals("Add structure: walk through Situation → Task → Action → Result.", feedback[0])
    assertEquals("Tie your answer to the question: mention java, kafka.", feedback[1])
    assertEquals("Add a concrete number or outcome (e.g. users impacted, latency reduced).", feedback[2])
    assertEquals("Aim for 40–200 words — shorter and sharper.", feedback[3])
    assertEquals("Good start — add one concrete example and tighten the structure.", feedback[4])
  }

  @Test
  fun feedbackPicksStrongestDimensionAsPositive() {
    val feedback = InterviewRubric.buildFeedback("x", listOf("java"), RubricScores(10, 3, 2, 10))
    assertTrue(feedback.contains("Clear structure — easy to follow."))
    assertTrue(feedback.contains("Tie your answer to the question: mention java."))
  }

  @Test
  fun submitAnswerRejectsEmptyAnswerAndForeignQuestion() {
    authenticate()
    val session = InterviewSession(USER_ID, JOB_ID)
    whenever(sessions.findById(SESSION_ID)).thenReturn(Optional.of(session))
    whenever(jobs.findById(JOB_ID)).thenReturn(Optional.of(job()))
    val roleQuestions = listOf(question(1), question(2))
    whenever(questions.findByRoleOrderBySortOrderAsc("Backend")).thenReturn(roleQuestions)

    val empty =
      assertThrows(ResponseStatusException::class.java) {
        service().submitAnswer(SESSION_ID, roleQuestions[0].id, "  ")
      }
    assertEquals(400, empty.statusCode.value())

    val foreign =
      assertThrows(ResponseStatusException::class.java) {
        service().submitAnswer(SESSION_ID, UUID.randomUUID(), "an answer")
      }
    assertEquals(400, foreign.statusCode.value())
  }

  @Test
  fun submitAnswerForOtherUsersSessionIs404() {
    authenticate()
    val other = InterviewSession(UUID.randomUUID(), JOB_ID)
    whenever(sessions.findById(SESSION_ID)).thenReturn(Optional.of(other))

    val ex =
      assertThrows(ResponseStatusException::class.java) {
        service().submitAnswer(SESSION_ID, UUID.randomUUID(), "answer")
      }
    assertEquals(404, ex.statusCode.value())
  }

  @Test
  fun answeringAllRoleQuestionsCompletesSession() {
    authenticate()
    val session = InterviewSession(USER_ID, JOB_ID)
    whenever(sessions.findById(SESSION_ID)).thenReturn(Optional.of(session))
    val j = job()
    whenever(jobs.findById(JOB_ID)).thenReturn(Optional.of(j))
    val roleQuestions = listOf(question(1), question(2))
    whenever(questions.findByRoleOrderBySortOrderAsc("Backend")).thenReturn(roleQuestions)
    val q2 = roleQuestions[1]
    whenever(answers.findBySessionIdAndQuestionId(SESSION_ID, q2.id))
      .thenReturn(Optional.empty())
    whenever(answers.save(any())).thenAnswer { inv -> inv.getArgument<Answer>(0) }
    val first =
      Answer(
        SESSION_ID,
        roleQuestions[0].id,
        "first",
        5,
        5,
        5,
        5,
        50,
        listOf("Good start — add one concrete example and tighten the structure."),
      )
    val second =
      Answer(
        SESSION_ID,
        q2.id,
        "second",
        5,
        5,
        5,
        5,
        50,
        listOf("Good start — add one concrete example and tighten the structure."),
      )
    whenever(answers.findBySessionId(session.id)).thenReturn(listOf(first, second))
    whenever(sessions.save(any())).thenAnswer { inv -> inv.getArgument<InterviewSession>(0) }

    val dto =
      service().submitAnswer(
        SESSION_ID,
        q2.id,
        "Situation task action result with java and kafka for 5 users. " + words(40),
      )

    assertEquals(q2.id, dto.questionId)
    assertEquals("COMPLETED", session.status)
    assertTrue(session.completedAt != null)
  }

  @Test
  fun questionsFallBackToGeneralRole() {
    authenticate()
    val general =
      Question(
        "General",
        "Behavioral",
        "General question",
        listOf("situation", "action"),
        1,
      )
    whenever(questions.findByRoleOrderBySortOrderAsc("Backend")).thenReturn(emptyList())
    whenever(questions.findByRoleOrderBySortOrderAsc("General")).thenReturn(listOf(general))

    val found = service().roleQuestions("Backend")
    assertEquals(1, found.size)
    assertEquals("General", found[0].role)
  }
}
