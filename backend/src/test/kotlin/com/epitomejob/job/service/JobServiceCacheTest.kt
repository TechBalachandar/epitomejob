package com.epitomejob.job.service

import com.epitomejob.common.cache.InMemoryJsonCache
import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Instant

/**
 * JobService with a real JobSearchCache over an in-memory store: the
 * provider must be called once for two identical searches, and once per
 * search when the cache is absent (null).
 */
@ExtendWith(MockitoExtension::class)
class JobServiceCacheTest {
  @Mock
  private lateinit var jobs: JobRepository

  @Mock
  private lateinit var provider: JobProvider

  private val mapper: ObjectMapper =
    ObjectMapper()
      .registerModule(KotlinModule.Builder().build())
      .registerModule(JavaTimeModule())

  private fun job(): Job =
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
    )

  @Test
  fun identicalSearchesHitTheCache() {
    val pageable = PageRequest.of(0, 20)
    `when`(provider.search(JobSearchCriteria(query = "backend", pageable = pageable)))
      .thenReturn(PageImpl(listOf(job()), pageable, 1))
    val service = JobService(jobs, provider, JobSearchCache(InMemoryJsonCache(), mapper))

    service.search(JobSearchCriteria(query = "backend", pageable = pageable))
    val second = service.search(JobSearchCriteria(query = "backend", pageable = pageable))

    verify(provider, times(1)).search(JobSearchCriteria(query = "backend", pageable = pageable))
    assertEquals("Backend Engineer", second.content[0].title)
  }

  @Test
  fun noCacheMeansProviderEveryTime() {
    val pageable = PageRequest.of(0, 20)
    `when`(provider.search(JobSearchCriteria(query = "backend", pageable = pageable)))
      .thenReturn(PageImpl(listOf(job()), pageable, 1))
    val service = JobService(jobs, provider) // searchCache defaults to null

    service.search(JobSearchCriteria(query = "backend", pageable = pageable))
    service.search(JobSearchCriteria(query = "backend", pageable = pageable))

    verify(provider, times(2)).search(JobSearchCriteria(query = "backend", pageable = pageable))
  }
}
