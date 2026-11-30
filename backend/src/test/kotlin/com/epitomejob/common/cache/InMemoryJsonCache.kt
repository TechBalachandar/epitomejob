package com.epitomejob.common.cache

import java.time.Duration

/**
 * In-memory [JsonCache] for unit tests. No Redis, no mocks: the stampede
 * lock is a plain map entry, and [deleteByPattern] supports a trailing
 * `*` only (the only shape production code uses).
 */
class InMemoryJsonCache : JsonCache {
  val store = LinkedHashMap<String, String>()

  override fun get(key: String): String? = store[key]

  override fun put(
    key: String,
    value: String,
    ttl: Duration,
  ) {
    store[key] = value
  }

  override fun delete(key: String) {
    store.remove(key)
  }

  override fun deleteByPattern(pattern: String) {
    val prefix = pattern.removeSuffix("*")
    store.keys.filter { it.startsWith(prefix) }.forEach { store.remove(it) }
  }

  override fun setIfAbsent(
    key: String,
    value: String,
    ttl: Duration,
  ): Boolean =
    if (store.containsKey(key)) {
      false
    } else {
      store[key] = value
      true
    }

  override fun releaseLock(
    key: String,
    token: String,
  ): Boolean =
    if (store[key] == token) {
      store.remove(key)
      true
    } else {
      false
    }

  /**
   * Test-only: drop [key] as if its TTL had expired, so a test can
   * drive the "holder's refill outlives the lock TTL" interleaving
   * without waiting out a real TTL.
   */
  fun simulateLockExpiry(key: String) {
    store.remove(key)
  }
}
