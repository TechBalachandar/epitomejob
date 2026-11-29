package com.epitomejob.job.service

import com.epitomejob.common.cache.JsonCache
import com.epitomejob.common.util.HashUtil
import com.epitomejob.job.dto.JobDto
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import java.time.Duration

/**
 * Cache-aside for GET /jobs (System Design p.2). Job listings change on
 * the order of hours but are read on every Jobs page visit; without this
 * every call hits the live Adzuna API. The cache key is a SHA-256 of the
 * canonical filter set, so identical searches share one entry and
 * parameter order can never split it. A page is cached whole (15 min
 * TTL, ±10% jitter in [JsonCache]); an unreadable entry is treated as a
 * miss and overwritten by the next refill.
 *
 * Jackson cannot round-trip Spring's PageImpl directly (no default
 * constructor), so the page is stored as the plain [CachedJobPage]
 * record below.
 */
@Service
class JobSearchCache(private val cache: JsonCache, private val mapper: ObjectMapper) {

  private val log = LoggerFactory.getLogger(JobSearchCache::class.java)

  /** Serialised page: content + the pagination fields PageImpl needs. */
  data class CachedJobPage(
    val content: List<JobDto>,
    val totalElements: Long,
    val number: Int,
    val size: Int
  ) {
    fun toPage(): Page<JobDto> = PageImpl(content, PageRequest.of(number, size), totalElements)

    companion object {
      fun from(page: Page<JobDto>) =
        CachedJobPage(page.content, page.totalElements, page.number, page.size)
    }
  }

  /**
   * Cache-aside search: hit returns the stored page; miss runs [loader]
   * (provider, else seed fallback) under the stampede lock in
   * [JsonCache.getOrRefill] and stores the result.
   */
  fun search(
    query: String?,
    location: String?,
    workType: String?,
    sponsorsH1b: Boolean?,
    source: String?,
    pageable: Pageable,
    loader: () -> Page<JobDto>
  ): Page<JobDto> =
    cache.getOrRefill(
      keyFor(query, location, workType, sponsorsH1b, source, pageable.pageNumber, pageable.pageSize),
      TTL,
      { page -> mapper.writeValueAsString(CachedJobPage.from(page)) },
      { raw ->
        runCatching { mapper.readValue<CachedJobPage>(raw).toPage() }
          .onFailure { log.warn("Cached job page is unreadable; treating as a miss: {}", it.message) }
          .getOrNull()
      },
      loader
    )

  fun keyFor(
    query: String?,
    location: String?,
    workType: String?,
    sponsorsH1b: Boolean?,
    source: String?,
    page: Int,
    size: Int
  ): String {
    val canonical = listOf(
      "q=${query.orEmpty()}",
      "loc=${location.orEmpty()}",
      "wt=${workType.orEmpty()}",
      "h1b=${sponsorsH1b?.toString().orEmpty()}",
      "src=${source.orEmpty()}",
      "p=$page",
      "s=$size"
    ).joinToString("|")
    return PREFIX + HashUtil.sha256(canonical)
  }

  companion object {
    const val PREFIX = "jobs:search:"
    val TTL: Duration = Duration.ofMinutes(15)
  }
}
