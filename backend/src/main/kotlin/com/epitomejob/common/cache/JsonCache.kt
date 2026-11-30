package com.epitomejob.common.cache

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.ScanOptions
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

private val log = LoggerFactory.getLogger(JsonCache::class.java)

/**
 * How a cached value is written to and read from its String form. The
 * serialize/deserialize pair travels together so [JsonCache.getOrRefill]
 * takes one codec instead of two loose lambdas.
 */
data class CacheCodec<T>(
  val serialize: (T) -> String,
  val deserialize: (String) -> T?,
)

/**
 * Refill-lock TTL.
 *
 * 30s was too short: a refill fans out to slow external job providers,
 * and the longest bounded downstream call in this codebase is the
 * agent-brain read timeout of 120s
 * (AppConstants.Coach.AGENT_BRAIN_READ_TIMEOUT_SECONDS). A lock that
 * expires mid-refill lets a second caller take the lock, and the first
 * holder must then not release the second holder's lock (see
 * [JsonCache.releaseLock]). 120s covers that worst case.
 *
 * A long TTL is safe here: waiters only wait [JsonCache.getOrRefill]'s
 * `maxWait` (default 1s) and then compute without storing, so a stale
 * lock never blocks a request — it only delays the next
 * stampede-protected refill by at most the TTL.
 */
private const val LOCK_TTL_SECONDS = 120L
private val LOCK_TTL: Duration = Duration.ofSeconds(LOCK_TTL_SECONDS)
private const val REFILL_POLL_MS = 50L
private const val MIN_JITTER_SPREAD_MS = 1_000L

/**
 * String cache over the shared Redis (the same Redis the gateway uses for
 * rate limiting). Holds ONLY disposable derived data — job-search pages
 * and match scores (System Design p.2). Every method is fail-open: a
 * Redis outage degrades to "compute every time" and logs a warning,
 * never to a failed request.
 */
interface JsonCache {
  fun get(key: String): String?

  fun put(
    key: String,
    value: String,
    ttl: Duration,
  )

  fun delete(key: String)

  fun deleteByPattern(pattern: String)

  fun setIfAbsent(
    key: String,
    value: String,
    ttl: Duration,
  ): Boolean

  /**
   * Releases a lock taken with [setIfAbsent] — but ONLY if [token] is
   * still the value stored under [key].
   *
   * A plain `delete(key)` is not ownership-safe: if the holder's refill
   * outlives the lock TTL, another caller can take the lock, and the
   * first holder's unconditional delete would then release the second
   * holder's lock, allowing duplicate provider calls. The compare and
   * delete must be atomic (a Lua script on Redis); a get-then-delete in
   * application code has the same race. Returns true when the caller's
   * lock was released, false when the key holds a different token (or
   * is already gone). Fail-open: a Redis failure returns false and the
   * lock simply expires on its own TTL.
   */
  fun releaseLock(
    key: String,
    token: String,
  ): Boolean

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
    codec: CacheCodec<T>,
    loader: () -> T,
    maxWait: Duration = Duration.ofSeconds(1),
  ): T = readCached(key, codec) ?: refill(key, ttl, codec, loader, maxWait) ?: loader()

  /** The cached value when present and readable, else null (a miss). */
  private fun <T> readCached(
    key: String,
    codec: CacheCodec<T>,
  ): T? {
    val cached = get(key) ?: return null
    return codec.deserialize(cached)
  }

  /**
   * Runs [loader] under the refill lock and stores the result; when
   * another caller holds the lock, waits up to [maxWait] for its write
   * and re-reads. Returns null when there is still nothing cached after
   * the wait (the caller then computes without storing).
   */
  private fun <T> refill(
    key: String,
    ttl: Duration,
    codec: CacheCodec<T>,
    loader: () -> T,
    maxWait: Duration,
  ): T? {
    val lockKey = "$key:refill-lock"
    // Unique owner token per acquisition: the lock value identifies its
    // holder, so releaseLock can refuse to release another holder's lock.
    val lockToken = UUID.randomUUID().toString()
    if (!setIfAbsent(lockKey, lockToken, LOCK_TTL)) {
      return waitForRefill(key, codec, maxWait)
    }
    try {
      val value = loader()
      runCatching { put(key, codec.serialize(value), ttl) }
        .onFailure { log.warn("Could not cache {}: {}", key, it.message) }
      return value
    } finally {
      releaseLock(lockKey, lockToken)
    }
  }

  /** Polls for another holder's refill until [maxWait] elapses. */
  private fun <T> waitForRefill(
    key: String,
    codec: CacheCodec<T>,
    maxWait: Duration,
  ): T? {
    val deadline = System.currentTimeMillis() + maxWait.toMillis()
    var found: T? = null
    while (found == null && System.currentTimeMillis() < deadline) {
      try {
        Thread.sleep(REFILL_POLL_MS)
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        break
      }
      found = readCached(key, codec)
    }
    return found
  }
}

/**
 * [JsonCache] on the shared Redis. All operations catch their own
 * failures and log them — the cache must never break a request.
 */
@Service
class RedisJsonCache(
  private val redis: StringRedisTemplate,
) : JsonCache {
  private val log = LoggerFactory.getLogger(RedisJsonCache::class.java)

  override fun get(key: String): String? =
    runCatching { redis.opsForValue().get(key) }
      .onFailure { log.warn("Redis GET failed for {}; treating as a miss: {}", key, it.message) }
      .getOrNull()

  override fun put(
    key: String,
    value: String,
    ttl: Duration,
  ) {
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
      redis
        .scan(
          ScanOptions
            .scanOptions()
            .match(pattern)
            .count(SCAN_BATCH)
            .build(),
        ).use { cursor ->
          val keys = buildList { while (cursor.hasNext()) add(cursor.next()) }
          if (keys.isNotEmpty()) redis.delete(keys)
        }
    }.onFailure {
      log.warn("Redis SCAN/DEL failed for pattern {}; keys may be stale: {}", pattern, it.message)
    }
  }

  override fun setIfAbsent(
    key: String,
    value: String,
    ttl: Duration,
  ): Boolean =
    runCatching { redis.opsForValue().setIfAbsent(key, value, ttl) == true }
      .onFailure {
        log.warn("Redis SETNX failed for {}; treating as lock not acquired: {}", key, it.message)
      }.getOrDefault(false)

  override fun releaseLock(
    key: String,
    token: String,
  ): Boolean =
    runCatching { redis.execute(RELEASE_LOCK_SCRIPT, listOf(key), token) == 1L }
      .onFailure {
        log.warn("Redis lock release failed for {}; lock expires on its TTL: {}", key, it.message)
      }.getOrDefault(false)

  private fun jitter(ttl: Duration): Duration {
    val millis = ttl.toMillis()
    val spread = (millis * JITTER_FRACTION).toLong().coerceAtLeast(MIN_JITTER_SPREAD_MS)
    return Duration.ofMillis(millis + ThreadLocalRandom.current().nextLong(-spread, spread + 1))
  }

  companion object {
    private const val JITTER_FRACTION = 0.10
    private const val SCAN_BATCH = 500L

    /**
     * Atomic compare-and-delete: delete KEYS[1] only when it still
     * holds ARGV[1] (the releasing caller's owner token). Returns 1
     * when the lock was released, 0 when it belongs to someone else.
     * The check and the delete run in one script, so no other client
     * can take the lock between them.
     */
    private val RELEASE_LOCK_SCRIPT =
      DefaultRedisScript<Long>(
        "if redis.call('get', KEYS[1]) == ARGV[1] then " +
          "return redis.call('del', KEYS[1]) else return 0 end",
        Long::class.java,
      )
  }
}
