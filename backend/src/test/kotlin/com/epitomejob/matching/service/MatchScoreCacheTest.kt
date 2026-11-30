package com.epitomejob.matching.service

import com.epitomejob.common.cache.InMemoryJsonCache
import com.epitomejob.job.dto.JobDto
import com.epitomejob.job.model.Job
import com.epitomejob.matching.dto.MatchDto
import com.epitomejob.matching.dto.MatchReasonDto
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class MatchScoreCacheTest {
  private val mapper: ObjectMapper =
    ObjectMapper()
      .registerModule(KotlinModule.Builder().build())
      .registerModule(JavaTimeModule())

  private val userId: UUID = UUID.randomUUID()
  private val resumeId: UUID = UUID.randomUUID()

  private fun match(score: Int): MatchDto {
    val job =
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
    return MatchDto(
      JobDto.from(job),
      score,
      listOf(MatchReasonDto("Skills: Java (+50)", 50)),
      listOf("Missing skill: Kafka"),
      "resume",
    )
  }

  @Test
  fun secondIdenticalCallDoesNotCallLoader() {
    val cache = MatchScoreCache(InMemoryJsonCache(), mapper)
    var loads = 0

    val first =
      cache.matchesForMe(userId, resumeId) {
        ++loads
        listOf(match(80))
      }
    val second =
      cache.matchesForMe(userId, resumeId) {
        ++loads
        listOf(match(80))
      }

    assertEquals(1, loads)
    assertEquals(80, first[0].score)
    assertEquals(80, second[0].score)
    assertEquals("Skills: Java (+50)", second[0].reasons[0].label)
  }

  @Test
  fun latestAndSpecificResumeAreDifferentKeys() {
    val cache = MatchScoreCache(InMemoryJsonCache(), mapper)
    assertNotEquals(cache.keyFor(userId, null), cache.keyFor(userId, resumeId))
    assertNotEquals(cache.keyFor(userId, resumeId), cache.keyFor(UUID.randomUUID(), resumeId))
  }

  @Test
  fun evictForUserDropsBothLatestAndSpecificEntries() {
    val backing = InMemoryJsonCache()
    val cache = MatchScoreCache(backing, mapper)
    var loads = 0
    cache.matchesForMe(userId, null) {
      ++loads
      listOf(match(70))
    }
    cache.matchesForMe(userId, resumeId) {
      ++loads
      listOf(match(80))
    }
    assertEquals(2, loads)

    cache.evictForUser(userId)

    cache.matchesForMe(userId, null) {
      ++loads
      listOf(match(70))
    }
    cache.matchesForMe(userId, resumeId) {
      ++loads
      listOf(match(80))
    }
    assertEquals(4, loads, "both entries must recompute after eviction")
  }

  @Test
  fun evictForUserLeavesOtherUsersAlone() {
    val cache = MatchScoreCache(InMemoryJsonCache(), mapper)
    val other = UUID.randomUUID()
    var loads = 0
    cache.matchesForMe(other, null) {
      ++loads
      listOf(match(70))
    }
    cache.evictForUser(userId)
    cache.matchesForMe(other, null) {
      ++loads
      listOf(match(70))
    }
    assertEquals(1, loads, "another user's entry must survive the eviction")
  }

  @Test
  fun ttlIsFiveMinutes() {
    assertEquals(Duration.ofMinutes(5), MatchScoreCache.TTL)
    assertEquals("matches:", MatchScoreCache.PREFIX)
  }
}
