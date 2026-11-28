package com.epitomejob.approval.service

import com.epitomejob.approval.model.Approval
import com.epitomejob.approval.repository.ApprovalRepository
import com.epitomejob.job.model.Job
import com.epitomejob.notification.service.NotificationService
import com.epitomejob.tracker.dto.TrackerDto
import com.epitomejob.tracker.model.TrackerEntry
import com.epitomejob.tracker.service.TrackerService
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ApprovalServiceTest {

  companion object {
    private val USER_ID: UUID = UUID.randomUUID()
    private val APPROVAL_ID: UUID = UUID.randomUUID()
    private val JOB_ID: UUID = UUID.randomUUID()
    private val RESUME_ID: UUID = UUID.randomUUID()
    private val TRACKER_ID: UUID = UUID.randomUUID()
  }

  @Mock
  private lateinit var approvals: ApprovalRepository

  @Mock
  private lateinit var notifications: NotificationService

  @Mock
  private lateinit var tracker: TrackerService

  @AfterEach
  fun clearContext() {
    SecurityContextHolder.clearContext()
  }

  private fun authenticate() {
    SecurityContextHolder.getContext().authentication =
      UsernamePasswordAuthenticationToken(USER_ID.toString(), null, emptyList())
  }

  private fun service(): ApprovalService {
    return ApprovalService(approvals, notifications, tracker, ObjectMapper())
  }

  private fun pendingApproval(): Approval {
    return Approval(
      USER_ID, "CREATE_APPLICATION", "{\"jobId\":\"job-1\"}",
      "token-hash", Instant.now().plusSeconds(3600L)
    )
  }

  private fun applyJobApproval(payload: String): Approval {
    return Approval(
      USER_ID, "APPLY_JOB", payload,
      "token-hash", Instant.now().plusSeconds(3600L)
    )
  }

  private fun appliedDto(): TrackerDto {
    val job = Job("Senior Software Engineer, Backend (Java)", "Northwind Health Systems",
      "Reston, VA", "Hybrid", 145000, 175000, true,
      listOf("Java 21", "Spring Boot", "Kafka"), "Backend APIs.", "Backend",
      Instant.parse("2026-11-10T09:00:00Z"))
    val entry = TrackerEntry(userId = USER_ID, jobId = JOB_ID, resumeId = RESUME_ID,
      status = "APPLIED")
    return TrackerDto.from(entry, job)
  }

  @Test
  fun proposeCreatesPendingApprovalExpiringIn24Hours() {
    authenticate()
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    val created = service().propose("CREATE_APPLICATION", "{\"jobId\":\"job-1\"}")

    assertEquals("PENDING", created.status)
    assertEquals("CREATE_APPLICATION", created.action)
    assertTrue(
      created.expiresAt.isAfter(Instant.now().plusSeconds(23 * 3600L)),
      "approval must expire ~24h after proposal"
    )
    assertTrue(created.expiresAt.isBefore(Instant.now().plusSeconds(25 * 3600L)))
  }

  @Test
  fun proposeCreatesApprovalProposedNotification() {
    authenticate()
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    service().propose("APPLY_JOB", "{\"jobId\":\"job-1\"}")

    verify(notifications).create(
      eq(USER_ID), eq("APPROVAL_PROPOSED"),
      eq("Approval proposed: Apply for a job"),
      eq("Review it in your approvals inbox to approve or reject it."),
      eq("/approvals")
    )
  }

  @Test
  fun proposeUnknownActionUsesActionItselfAsLabel() {
    authenticate()
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    service().propose("SOMETHING_ELSE", "{}")

    verify(notifications).create(
      eq(USER_ID), eq("APPROVAL_PROPOSED"),
      eq("Approval proposed: SOMETHING_ELSE"), any(), any()
    )
  }

  @Test
  fun approveSetsApprovedAndDecidedAt() {
    authenticate()
    val approval = pendingApproval()
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    val decided = service().decide(APPROVAL_ID, true)

    assertEquals("APPROVED", decided.status)
    assertNotNull(decided.decidedAt)
  }

  @Test
  fun rejectSetsRejected() {
    authenticate()
    val approval = pendingApproval()
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    assertEquals("REJECTED", service().decide(APPROVAL_ID, false).status)
  }

  // ---- F6: approving APPLY_JOB executes the tracker update server-side ----

  @Test
  fun approveApplyJobExecutesTrackerUpdateWithTrackerId() {
    authenticate()
    val approval = applyJobApproval(
      "{\"jobId\":\"$JOB_ID\",\"resumeId\":\"$RESUME_ID\",\"trackerId\":\"$TRACKER_ID\"}"
    )
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }
    whenever(tracker.markApplied(any(), any(), any())).thenReturn(appliedDto())

    val decided = service().decide(APPROVAL_ID, true)

    assertEquals("APPROVED", decided.status)
    verify(tracker).markApplied(eq(JOB_ID), eq(RESUME_ID), eq(TRACKER_ID))
  }

  @Test
  fun approveApplyJobWithoutTrackerIdFallsBackToJobId() {
    authenticate()
    val approval = applyJobApproval("{\"jobId\":\"$JOB_ID\",\"resumeId\":\"$RESUME_ID\"}")
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }
    whenever(tracker.markApplied(any(), any(), any())).thenReturn(appliedDto())

    val decided = service().decide(APPROVAL_ID, true)

    assertEquals("APPROVED", decided.status)
    verify(tracker).markApplied(eq(JOB_ID), eq(RESUME_ID), isNull())
  }

  @Test
  fun approveApplyJobExecutionFailureLeavesApprovalPending() {
    authenticate()
    val approval = applyJobApproval("{\"jobId\":\"$JOB_ID\"}")
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(tracker.markApplied(any(), any(), any()))
      .thenThrow(ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found"))

    val ex = assertThrows(ResponseStatusException::class.java) {
      service().decide(APPROVAL_ID, true)
    }
    assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
    // The status change is never persisted: the approval stays PENDING and
    // can be approved again once the tracker problem is fixed (retryable).
    verify(approvals, never()).save(any())
  }

  @Test
  fun approveApplyJobWithMalformedPayloadIs400() {
    authenticate()
    val approval = applyJobApproval("{not json")
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))

    val ex = assertThrows(ResponseStatusException::class.java) {
      service().decide(APPROVAL_ID, true)
    }
    assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
    verify(approvals, never()).save(any())
  }

  @Test
  fun rejectApplyJobExecutesNothing() {
    authenticate()
    val approval = applyJobApproval("{\"jobId\":\"$JOB_ID\"}")
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    assertEquals("REJECTED", service().decide(APPROVAL_ID, false).status)
    verify(tracker, never()).markApplied(any(), any(), any())
  }

  @Test
  fun approveTwiceExecutesOnce() {
    authenticate()
    val approval = pendingApproval()
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(approval))
    whenever(approvals.save(any())).thenAnswer { inv -> inv.getArgument<Approval>(0) }

    service().decide(APPROVAL_ID, true)
    val second = service().decide(APPROVAL_ID, true)

    assertEquals("APPROVED", second.status)
    verify(approvals, times(1)).save(any())
  }

  @Test
  fun decidingAnotherUsersApprovalIsNotFound() {
    authenticate()
    val other = Approval(
      UUID.randomUUID(), "CREATE_APPLICATION", "{}",
      "token-hash", Instant.now().plusSeconds(3600L)
    )
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(other))

    val ex = assertThrows(ResponseStatusException::class.java) {
      service().decide(APPROVAL_ID, true)
    }
    assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
  }

  @Test
  fun decidingMissingApprovalIsNotFound() {
    authenticate()
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.empty())

    val ex = assertThrows(ResponseStatusException::class.java) {
      service().decide(APPROVAL_ID, true)
    }
    assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
  }

  @Test
  fun decidingExpiredApprovalIsGone() {
    authenticate()
    val expired = Approval(
      USER_ID, "CREATE_APPLICATION", "{}",
      "token-hash", Instant.now().minusSeconds(60L)
    )
    whenever(approvals.findById(APPROVAL_ID)).thenReturn(Optional.of(expired))

    val ex = assertThrows(ResponseStatusException::class.java) {
      service().decide(APPROVAL_ID, true)
    }
    assertEquals(HttpStatus.GONE, ex.statusCode)
  }

  @Test
  fun pendingMineReturnsOnlyPending() {
    authenticate()
    val approval = pendingApproval()
    whenever(approvals.findByUserIdAndStatusOrderByExpiresAtAsc(USER_ID, "PENDING"))
      .thenReturn(listOf(approval))

    assertEquals(listOf(approval), service().pendingMine())
    val status = argumentCaptor<String>()
    verify(approvals).findByUserIdAndStatusOrderByExpiresAtAsc(any(), status.capture())
    assertEquals("PENDING", status.firstValue)
  }
}
