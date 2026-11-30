package com.epitomejob.job.service

import com.epitomejob.common.cache.InMemoryJsonCache
import com.epitomejob.job.dto.JobDto
import com.epitomejob.job.model.Job
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Duration
import java.time.Instant

class JobSearchCacheTest {
  private val mapper: ObjectMapper =
    ObjectMapper()
      .registerModule(KotlinModule.Builder().build())
      .registerModule(JavaTimeModule())

  private fun jobDto(title: String): JobDto {
    val job =
      Job(
        title,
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
    return JobDto.from(job)
  }

  private fun page(vararg titles: String): Page<JobDto> {
    val content = titles.map { jobDto(it) }
    return PageImpl(content, PageRequest.of(0, 20), content.size.toLong())
  }

  @Test
  fun keyIsStableForSameFilters() {
    val cache = JobSearchCache(InMemoryJsonCache(), mapper)
    val criteria = fullCriteria()
    val a = cache.keyFor(criteria)
    val b = cache.keyFor(criteria)
    assertEquals(a, b)
    assertTrue(a.startsWith(JobSearchCache.PREFIX))
  }

  @Test
  fun keyDiffersWhenAnyFilterDiffers() {
    val cache = JobSearchCache(InMemoryJsonCache(), mapper)
    val criteria = fullCriteria()
    val base = cache.keyFor(criteria)
    assertNotEquals(base, cache.keyFor(criteria.copy(query = "ai")))
    assertNotEquals(base, cache.keyFor(criteria.copy(pageable = PageRequest.of(1, 20))))
    assertNotEquals(base, cache.keyFor(criteria.copy(pageable = PageRequest.of(0, 10))))
    assertNotEquals(base, cache.keyFor(criteria.copy(sponsorsH1b = false)))
  }

  /** Every filter set, so the key tests can vary one field with copy(). */
  private fun fullCriteria(): JobSearchCriteria =
    JobSearchCriteria(
      query = "backend",
      location = "Reston",
      workType = "Hybrid",
      sponsorsH1b = true,
      source = "adzuna",
      pageable = PageRequest.of(0, 20),
    )

  @Test
  fun nullAndEmptyFiltersShareAKey() {
    val cache = JobSearchCache(InMemoryJsonCache(), mapper)
    assertEquals(
      cache.keyFor(JobSearchCriteria(pageable = PageRequest.of(0, 20))),
      cache.keyFor(
        JobSearchCriteria(
          query = "",
          location = "",
          workType = "",
          source = "",
          pageable = PageRequest.of(0, 20),
        ),
      ),
    )
  }

  @Test
  fun secondIdenticalSearchDoesNotCallLoader() {
    val backing = InMemoryJsonCache()
    val cache = JobSearchCache(backing, mapper)
    var loads = 0
    val pageable = PageRequest.of(0, 20)

    val first =
      cache.search(JobSearchCriteria(query = "backend", pageable = pageable)) {
        ++loads
        page("A", "B")
      }
    val second =
      cache.search(JobSearchCriteria(query = "backend", pageable = pageable)) {
        ++loads
        page("A", "B")
      }

    assertEquals(1, loads)
    assertEquals(listOf("A", "B"), first.content.map { it.title })
    assertEquals(listOf("A", "B"), second.content.map { it.title })
    assertEquals(2L, second.totalElements)
    assertEquals(0, second.number)
    assertEquals(20, second.size)
  }

  @Test
  fun differentPageLoadsAgain() {
    val cache = JobSearchCache(InMemoryJsonCache(), mapper)
    var loads = 0
    cache.search(JobSearchCriteria(pageable = PageRequest.of(0, 20))) {
      ++loads
      page("A")
    }
    cache.search(JobSearchCriteria(pageable = PageRequest.of(1, 20))) {
      ++loads
      page("B")
    }
    assertEquals(2, loads)
  }

  @Test
  fun unreadableEntryRefills() {
    val backing = InMemoryJsonCache()
    val cache = JobSearchCache(backing, mapper)
    backing.store[cache.keyFor(JobSearchCriteria(pageable = PageRequest.of(0, 20)))] = "not json at all"
    var loads = 0

    val result =
      cache.search(JobSearchCriteria(pageable = PageRequest.of(0, 20))) {
        ++loads
        page("A")
      }

    assertEquals(1, loads)
    assertEquals("A", result.content[0].title)
  }

  @Test
  fun ttlIsFifteenMinutes() {
    assertEquals(Duration.ofMinutes(15), JobSearchCache.TTL)
    assertEquals("jobs:search:", JobSearchCache.PREFIX)
  }
}
