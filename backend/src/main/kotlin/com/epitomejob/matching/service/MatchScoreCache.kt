package com.epitomejob.matching.service

import com.epitomejob.common.cache.CacheCodec
import com.epitomejob.common.cache.JsonCache
import com.epitomejob.matching.dto.MatchDto
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.UUID

/**
 * Cache-aside for GET /matching (System Design p.2). Match scores are
 * recomputed from the user's resume + profile on every call; the inputs
 * change rarely (a resume upload, a profile edit) but the read is hot.
 * 5 min TTL, and every write to the inputs evicts the user's entries
 * (delete-on-write): [ProfileService.upsertMe] and
 * [com.epitomejob.resume.service.ResumeService.upload] call
 * [evictForUser]. A match computed from stale inputs is worse than a
 * slow one, so eviction is unconditional — no "update the cache in
 * place" path exists.
 */
@Service
class MatchScoreCache(
  private val cache: JsonCache,
  private val mapper: ObjectMapper,
) {
  private val log = LoggerFactory.getLogger(MatchScoreCache::class.java)

  /**
   * Cache-aside match list: hit returns the stored scores; miss runs
   * [loader] (full recompute) under the stampede lock in
   * [JsonCache.getOrRefill] and stores the result.
   */
  fun matchesForMe(
    userId: UUID,
    resumeId: UUID?,
    loader: () -> List<MatchDto>,
  ): List<MatchDto> =
    cache.getOrRefill(
      keyFor(userId, resumeId),
      TTL,
      CacheCodec(
        { matches -> mapper.writeValueAsString(matches) },
        { raw ->
          runCatching { mapper.readValue<List<MatchDto>>(raw) }
            .onFailure { log.warn("Cached match list is unreadable; treating as a miss: {}", it.message) }
            .getOrNull()
        },
      ),
      loader,
    )

  /** Delete-on-write: drop every cached match list for one user. */
  fun evictForUser(userId: UUID) {
    cache.deleteByPattern("$PREFIX$userId:*")
  }

  fun keyFor(
    userId: UUID,
    resumeId: UUID?,
  ): String = PREFIX + userId + ":" + (resumeId?.toString() ?: "latest")

  companion object {
    const val PREFIX = "matches:"
    val TTL: Duration = Duration.ofMinutes(5)
  }
}
