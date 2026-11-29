package com.epitomejob.common.cache

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.ScanOptions
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.concurrent.ThreadLocalRandom

private val log = LoggerFactory.getLogger(JsonCache::class.java)
private val LOCK_TTL: Duration = Duration.ofSeconds(30)
private const val REFILL_POLL_MS = 50L

/**
 * String cache over the shared Redis (the same Redis the gateway uses for
 * rate limiting). Holds ONLY disposable derived data — job-search pages
 * and match scores (System Design p.2). Every method is fail-open: a
 * Redis outage degrades to "compute every time" and logs a warning,
 * never to a failed request.
 */
interface JsonCache {

  fun get(key: String): String?

  fun put(key: String, value: String, ttl: Duration)

  fun delete(key: String)

  fun deleteByPattern(pattern: String)

  fun setIfAbsent(key: String, value: String, ttl: Duration): Boolean

  /**
   * Cache-aside with stampede protection (System Design p.2).
   *
   * 1. Read-through: return the cached value when present and readable.
   * 2. The first caller to miss takes a short-lived refill lock and runs
   *    [loader]; every other caller waits up to [maxWait] for that write
   *    and then re-reads — so a hot key expiring does not send N identical
   *    provider calls at once (thundering herd).
   * 3. A caller that is still empty after the wait computes without
   *    storing: the page is never blocked on the cache.
   */
  fun <T> getOrRefill(
    key: String,
    ttl: Duration,
    serialize: (T) -> String,
    deserialize: (String) -> T?,
    loader: () -> T,
    maxWait: Duration = Duration.ofMillis(1000)
  ): T {
    val cached = get(key)
    if (cached != null) {
      deserialize(cached)?.let { return it }
    }
    val lockKey = "$key:refill-lock"
    if (setIfAbsent(lockKey, "1", LOCK_TTL)) {
      try {
        val value = loader()
        runCatching { put(key, serialize(value), ttl) }
          .onFailure { log.warn("Could not cache {}: {}", key, it.message) }
        return value
      } finally {
        delete(lockKey)
      }
    }
    val deadline = System.currentTimeMillis() + maxWait.toMillis()
    while (System.currentTimeMillis() < deadline) {
      try {
        Thread.sleep(REFILL_POLL_MS)
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        return loader()
      }
      val retry = get(key)
      if (retry != null) {
        deserialize(retry)?.let { return it }
      }
    }
    return loader()
  }
}

/**
 * [JsonCache] on the shared Redis. All operations catch their own
 * failures and log them — the cache must never break a request.
 */
@Service
class RedisJsonCache(private val redis: StringRedisTemplate) : JsonCache {

  private val log = LoggerFactory.getLogger(RedisJsonCache::class.java)

  override fun get(key: String): String? =
    runCatching { redis.opsForValue().get(key) }
      .onFailure { log.warn("Redis GET failed for {}; treating as a miss: {}", key, it.message) }
      .getOrNull()

  override fun put(key: String, value: String, ttl: Duration) {
    // TTL jitter (±10%, at least 1s): keys written in the same second must
    // not expire in the same second, or every reader refills at once.
    val jittered = jitter(ttl)
    runCatching { redis.opsForValue().set(key, value, jittered) }
      .onFailure { log.warn("Redis SET failed for {}; value not cached: {}", key, it.message) }
  }

  override fun delete(key: String) {
    runCatching { redis.delete(key) }
      .onFailure { log.warn("Redis DEL failed for {}: {}", key, it.message) }
  }

  override fun deleteByPattern(pattern: String) {
    runCatching {
      // SCAN, not KEYS: the keyspace also holds the gateway's rate-limit
      // counters, and KEYS would block the server while scanning it.
      // StringRedisTemplate.scan decodes keys to String and closes the
      // cursor for us (use {}); RedisConnection.scan is deprecated.
      redis.scan(ScanOptions.scanOptions().match(pattern).count(SCAN_BATCH).build()).use { cursor ->
        val keys = buildList { while (cursor.hasNext()) add(cursor.next()) }
        if (keys.isNotEmpty()) redis.delete(keys)
      }
    }.onFailure {
      log.warn("Redis SCAN/DEL failed for pattern {}; keys may be stale: {}", pattern, it.message)
    }
  }

  override fun setIfAbsent(key: String, value: String, ttl: Duration): Boolean =
    runCatching { redis.opsForValue().setIfAbsent(key, value, ttl) == true }
      .onFailure {
        log.warn("Redis SETNX failed for {}; treating as lock not acquired: {}", key, it.message)
      }
      .getOrDefault(false)

  private fun jitter(ttl: Duration): Duration {
    val millis = ttl.toMillis()
    val spread = (millis * JITTER_FRACTION).toLong().coerceAtLeast(1_000)
    return Duration.ofMillis(millis + ThreadLocalRandom.current().nextLong(-spread, spread + 1))
  }

  companion object {
    private const val JITTER_FRACTION = 0.10
    private const val SCAN_BATCH = 500L
  }
}
