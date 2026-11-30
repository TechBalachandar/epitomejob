package com.epitomejob.common.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.Cursor
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.script.RedisScript
import java.time.Duration

class JsonCacheTest {
  private val ttl: Duration = Duration.ofMinutes(15)

  // -- getOrRefill (stampede-protected cache-aside), via the in-memory fake --

  @Test
  fun missLoadsOnceAndSecondCallIsCached() {
    val cache = InMemoryJsonCache()
    var loads = 0
    val loader = {
      ++loads
      "v1"
    }

    val first = cache.getOrRefill("k", ttl, CacheCodec({ it }, { it }), loader)
    val second = cache.getOrRefill("k", ttl, CacheCodec({ it }, { it }), loader)

    assertEquals("v1", first)
    assertEquals("v1", second)
    assertEquals(1, loads, "loader must run once; the second call is a cache hit")
    assertEquals("v1", cache.store["k"])
  }

  @Test
  fun hitNeverCallsLoader() {
    val cache = InMemoryJsonCache()
    cache.store["k"] = "cached"
    var loads = 0

    val result =
      cache.getOrRefill("k", ttl, CacheCodec({ it }, { it }), {
        ++loads
        "fresh"
      })

    assertEquals("cached", result)
    assertEquals(0, loads)
  }

  @Test
  fun unreadableEntryRefillsAndOverwrites() {
    val cache = InMemoryJsonCache()
    cache.store["k"] = "garbage"
    var loads = 0
    val deserialize: (String) -> String? = { raw -> if (raw == "v1") "v1" else null }

    val result =
      cache.getOrRefill("k", ttl, CacheCodec({ it }, deserialize), {
        ++loads
        "v1"
      })

    assertEquals("v1", result)
    assertEquals(1, loads)
    assertEquals("v1", cache.store["k"])
  }

  @Test
  fun lockContentionComputesWithoutStoring() {
    val cache = InMemoryJsonCache()
    cache.store["k:refill-lock"] = "1" // another request holds the refill lock
    var loads = 0

    val result =
      cache.getOrRefill(
        "k",
        ttl,
        CacheCodec({ it }, { it }),
        {
          ++loads
          "v1"
        },
        Duration.ofMillis(50),
      )

    assertEquals("v1", result, "the page is never blocked on the cache")
    assertEquals(1, loads)
    assertFalse(cache.store.containsKey("k"), "the loser must not store over the holder")
  }

  @Test
  fun loaderFailureReleasesLock() {
    val cache = InMemoryJsonCache()

    assertThrows(IllegalStateException::class.java) {
      cache.getOrRefill<String>("k", ttl, CacheCodec({ it }, { it }), { throw IllegalStateException("boom") })
    }
    assertFalse(cache.store.containsKey("k:refill-lock"), "lock must be released on failure")
    assertTrue(cache.setIfAbsent("k:refill-lock", "1", ttl), "a later caller can take the lock")
  }

  // -- refill-lock ownership: a holder must never release another holder's lock --

  @Test
  fun expiredLockHolderDoesNotReleaseNewHoldersLock() {
    val cache = InMemoryJsonCache()
    val loader = {
      // Mid-refill the first holder's lock TTL lapses and a second
      // request takes the lock for the same key.
      cache.simulateLockExpiry("k:refill-lock")
      assertTrue(
        cache.setIfAbsent("k:refill-lock", "second-holder", ttl),
        "a second caller must be able to take the lock once the TTL lapses",
      )
      "v1"
    }

    val result = cache.getOrRefill("k", ttl, CacheCodec({ it }, { it }), loader)

    assertEquals("v1", result)
    assertEquals(
      "second-holder",
      cache.store["k:refill-lock"],
      "the first holder's release must not delete the second holder's lock",
    )
  }

  @Test
  fun releaseLockOnlyReleasesOwnToken() {
    val cache = InMemoryJsonCache()
    assertTrue(cache.setIfAbsent("lock", "owner-a", ttl))

    assertFalse(cache.releaseLock("lock", "owner-b"), "a non-owner must not release the lock")
    assertTrue(cache.store.containsKey("lock"), "the owner's lock must survive a foreign release")
    assertTrue(cache.releaseLock("lock", "owner-a"), "the owner must be able to release")
    assertFalse(cache.store.containsKey("lock"))
    assertFalse(cache.releaseLock("lock", "owner-a"), "releasing an already-gone lock is a no-op")
  }

  @Test
  fun redisReleaseLockRunsAtomicCompareAndDelete() {
    val template = CapturingTemplate()
    template.result = 1L

    assertTrue(RedisJsonCache(template).releaseLock("k:refill-lock", "tok-1"))

    val script = template.capturedScript ?: fail("releaseLock must run a Lua script")
    assertTrue(script.contains("redis.call('get'"), "script must read the stored token: $script")
    assertTrue(script.contains("redis.call('del'"), "script must delete only on a token match: $script")
    assertEquals(listOf("k:refill-lock"), template.capturedKeys)
    assertEquals(listOf("tok-1"), template.capturedArgs)
  }

  @Test
  fun redisReleaseLockReturnsFalseWhenLockBelongsToAnother() {
    val template = CapturingTemplate()
    template.result = 0L // script found a different token (or no key)

    assertFalse(RedisJsonCache(template).releaseLock("k:refill-lock", "tok-1"))
  }

  @Test
  fun redisReleaseLockFailureIsFailOpen() {
    val template = CapturingTemplate()
    template.fail = true

    assertFalse(RedisJsonCache(template).releaseLock("k:refill-lock", "tok-1")) // must not throw
  }

  /** StringRedisTemplate that records the Lua script [RedisJsonCache] runs. */
  private class CapturingTemplate : StringRedisTemplate() {
    var capturedScript: String? = null
    var capturedKeys: List<String>? = null
    var capturedArgs: List<Any?>? = null
    var result: Long? = 1L
    var fail: Boolean = false

    @Suppress("UNCHECKED_CAST")
    override fun <T> execute(
      script: RedisScript<T>,
      keys: List<String>,
      vararg args: Any?,
    ): T? {
      capturedScript = script.scriptAsString
      capturedKeys = keys
      capturedArgs = args.toList()
      if (fail) error("boom")
      return result as T?
    }
  }

  // -- RedisJsonCache: fail-open on a Redis outage --

  @Test
  fun redisGetFailureIsAMiss() {
    val template = mock<StringRedisTemplate>()
    whenever(template.opsForValue()).thenThrow(RuntimeException("boom"))

    assertNull(RedisJsonCache(template).get("k"))
  }

  @Test
  fun redisPutFailureDoesNotThrow() {
    val template = mock<StringRedisTemplate>()
    val ops = mock<ValueOperations<String, String>>()
    whenever(template.opsForValue()).thenReturn(ops)
    whenever(ops.set(any(), any(), any<Duration>())).thenThrow(RuntimeException("boom"))

    RedisJsonCache(template).put("k", "v", ttl) // must not throw
  }

  @Test
  fun redisSetIfAbsentFailureMeansLockNotAcquired() {
    val template = mock<StringRedisTemplate>()
    val ops = mock<ValueOperations<String, String>>()
    whenever(template.opsForValue()).thenReturn(ops)
    whenever(ops.setIfAbsent(any(), any(), any<Duration>())).thenThrow(RuntimeException("boom"))

    assertFalse(RedisJsonCache(template).setIfAbsent("k", "1", Duration.ofSeconds(30)))
  }

  @Test
  fun putJittersTtlWithinTenPercent() {
    val template = mock<StringRedisTemplate>()
    val ops = mock<ValueOperations<String, String>>()
    whenever(template.opsForValue()).thenReturn(ops)

    RedisJsonCache(template).put("k", "v", Duration.ofMinutes(15))

    val captor = argumentCaptor<Duration>()
    verify(ops).set(eq("k"), eq("v"), captor.capture())
    val actual = captor.firstValue.toMillis()
    assertTrue(actual in 810_000..990_000, "TTL $actual ms is outside ±10% of 15 min")
  }

  @Test
  fun deleteByPatternScansAndDeletesMatches() {
    val template = mock<StringRedisTemplate>()
    val cursor = mock<Cursor<String>>()
    whenever(cursor.hasNext()).thenReturn(true, false)
    whenever(cursor.next()).thenReturn("matches:u1:r1")
    whenever(template.scan(any())).thenReturn(cursor)

    RedisJsonCache(template).deleteByPattern("matches:u1:*")

    verify(template).delete(listOf("matches:u1:r1"))
  }

  @Test
  fun deleteByPatternFailureDoesNotThrow() {
    val template = mock<StringRedisTemplate>()
    whenever(template.scan(any())).thenThrow(RuntimeException("boom"))

    RedisJsonCache(template).deleteByPattern("matches:u1:*") // must not throw
  }
}
