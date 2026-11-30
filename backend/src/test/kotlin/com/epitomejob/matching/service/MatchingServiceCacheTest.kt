package com.epitomejob.matching.service

import com.epitomejob.common.cache.InMemoryJsonCache
import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import com.epitomejob.profile.model.Profile
import com.epitomejob.profile.repository.ProfileRepository
import com.epitomejob.resume.repository.ResumeRepository
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * MatchingService with a real MatchScoreCache over an in-memory store:
 * jobs.findAll() must run once for two identical matchesForMe() calls,
 * and once per call when the cache is absent (null).
 */
@ExtendWith(MockitoExtension::class)
class MatchingServiceCacheTest {
  companion object {
    private val USER_ID: UUID = UUID.randomUUID()
  }

  @Mock
  private lateinit var jobs: JobRepository

  @Mock
  private lateinit var profiles: ProfileRepository

  @Mock
  private lateinit var resumes: ResumeRepository

  private val mapper: ObjectMapper =
    ObjectMapper()
      .registerModule(KotlinModule.Builder().build())
      .registerModule(JavaTimeModule())

  @AfterEach
  fun clearContext() {
    SecurityContextHolder.clearContext()
  }

  private fun authenticate() {
    SecurityContextHolder.getContext().authentication =
      UsernamePasswordAuthenticationToken(USER_ID.toString(), null, listOf())
  }

  private fun stubCandidate() {
    val profile = Profile(USER_ID)
    profile.skills = mutableSetOf("Java")
    `when`(profiles.findByUserId(USER_ID)).thenReturn(Optional.of(profile))
    `when`(resumes.findByUserIdOrderByCreatedAtDesc(USER_ID)).thenReturn(emptyList())
    `when`(jobs.findAll()).thenReturn(
      listOf(
        Job(
          "Backend Engineer",
          "Northwind",
          "Reston, VA",
          "Hybrid",
          120000,
          160000,
          true,
          listOf("Java"),
          "Summary.",
          "Backend",
          Instant.parse("2026-11-10T09:00:00Z"),
        ),
      ),
    )
  }

  @Test
  fun identicalMatchesHitTheCache() {
    authenticate()
    stubCandidate()
    val service =
      MatchingService(
        jobs,
        profiles,
        resumes,
        MatchScoreCache(InMemoryJsonCache(), mapper),
      )

    val first = service.matchesForMe(null)
    val second = service.matchesForMe(null)

    verify(jobs, times(1)).findAll()
    assertEquals(first[0].score, second[0].score)
  }

  @Test
  fun noCacheMeansRecomputeEveryTime() {
    authenticate()
    stubCandidate()
    val service = MatchingService(jobs, profiles, resumes) // matchCache defaults to null

    service.matchesForMe(null)
    service.matchesForMe(null)

    verify(jobs, times(2)).findAll()
  }
}
