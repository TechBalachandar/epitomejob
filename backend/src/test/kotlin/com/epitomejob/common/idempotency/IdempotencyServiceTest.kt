package com.epitomejob.common.idempotency

import com.epitomejob.common.util.HashUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Idempotency-Key store against real Postgres (Flyway V11 runs here, so
 * this also proves the migration applies). Same container pattern as
 * GateJourneyIT; RustFS is needed because the app context builds the
 * BlobStorageService bean at startup (bucketExists on construction).
 */
@Testcontainers
// NOTE: do NOT use WebEnvironment.NONE here — SecurityConfig's filterChain
// takes HttpSecurity as a parameter, and that bean only exists with a web
// application type. NONE fails the whole context (all 4 tests error).
// MOCK (the default) starts no real server and loads the context fine.
@SpringBootTest
class IdempotencyServiceTest {
  companion object {
    @Container
    @JvmStatic
    val postgres: PostgreSQLContainer<*> =
      PostgreSQLContainer("pgvector/pgvector:pg16")
        .withDatabaseName("epitomejob")
        .withUsername("epitomejob")
        .withPassword("epitomejob-dev")

    @Container
    @JvmStatic
    val rustfs: GenericContainer<*> =
      GenericContainer("rustfs/rustfs:1.0.1")
        .withExposedPorts(9000, 9001)
        .withEnv("RUSTFS_ACCESS_KEY", "minioadmin")
        .withEnv("RUSTFS_SECRET_KEY", "minioadmin-dev")
        .withEnv("RUSTFS_ADDRESS", ":9000")
        .withEnv("RUSTFS_CONSOLE_ADDRESS", ":9001")
        .withEnv("RUSTFS_CONSOLE_ENABLE", "true")
        .waitingFor(Wait.forListeningPort())

    @DynamicPropertySource
    @JvmStatic
    fun properties(registry: DynamicPropertyRegistry) {
      registry.add("spring.datasource.url", postgres::getJdbcUrl)
      registry.add("spring.datasource.username", postgres::getUsername)
      registry.add("spring.datasource.password", postgres::getPassword)
      registry.add("app.minio.endpoint") { "http://localhost:${rustfs.getMappedPort(9000)}" }
      registry.add("app.minio.access-key") { "minioadmin" }
      registry.add("app.minio.secret-key") { "minioadmin-dev" }
      registry.add("app.minio.bucket") { "resumes" }
      registry.add("app.jwt.secret") { "test-secret-that-is-at-least-32-chars-long!!" }
    }
  }

  @Autowired
  private lateinit var service: IdempotencyService

  @Autowired
  private lateinit var keys: IdempotencyKeyRepository

  @Test
  fun firstBeginOwnsSecondSeesInFlightThenCompletedReplays() {
    val userId = UUID.randomUUID()

    val first = service.begin(userId, "key-1", "/tracker")
    assertTrue(first is BeginResult.Owned, "first begin must own the key")

    val second = service.begin(userId, "key-1", "/tracker")
    assertTrue(second is BeginResult.InFlight, "second begin while in flight must not execute")

    val owned = first as BeginResult.Owned
    service.complete(owned.record, 201, "{\"id\":\"abc\"}", "application/json")

    val third = service.begin(userId, "key-1", "/tracker")
    assertTrue(third is BeginResult.Completed, "after completion the key must replay")
    val completed = third as BeginResult.Completed
    assertEquals(201, completed.record.responseStatus)
    assertEquals("{\"id\":\"abc\"}", completed.record.responseBody)
    assertEquals("application/json", completed.record.contentType)
  }

  @Test
  fun keysAreScopedPerUser() {
    val key = "shared-key"
    val a = service.begin(UUID.randomUUID(), key, "/tracker")
    val b = service.begin(UUID.randomUUID(), key, "/tracker")
    assertTrue(a is BeginResult.Owned)
    assertTrue(b is BeginResult.Owned, "the same key for another user is a different row")
  }

  @Test
  fun discardLetsTheNextBeginOwnTheKey() {
    val userId = UUID.randomUUID()
    val first = service.begin(userId, "key-2", "/tracker") as BeginResult.Owned
    service.discard(first.record)

    val second = service.begin(userId, "key-2", "/tracker")
    assertTrue(second is BeginResult.Owned, "after discard a retry must re-execute")
  }

  @Test
  fun concurrentBeginsYieldExactlyOneOwner() {
    val userId = UUID.randomUUID()
    val pool = Executors.newFixedThreadPool(2)
    val start = CountDownLatch(1)
    val futures =
      (1..2).map {
        pool.submit<BeginResult> {
          start.await()
          service.begin(userId, "race-key", "/tracker")
        }
      }
    start.countDown()
    val results = futures.map { it.get() }
    pool.shutdown()

    assertEquals(1, results.count { it is BeginResult.Owned }, "exactly one request owns the key")
    assertEquals(1, results.count { it is BeginResult.InFlight }, "the loser sees in-flight")
  }

  // ---- Gate 1: the key is scoped to its request fingerprint ----

  @Test
  fun sameKeySameFingerprintReplays() {
    val userId = UUID.randomUUID()
    val bodyHash = HashUtil.sha256("{\"a\":1}")

    val first = service.begin(userId, "fp-key", "/tracker", "POST", bodyHash)
    assertTrue(first is BeginResult.Owned, "first begin must own the key")

    val second = service.begin(userId, "fp-key", "/tracker", "POST", bodyHash)
    assertTrue(second is BeginResult.InFlight, "same fingerprint while in flight must not execute")

    val owned = first as BeginResult.Owned
    service.complete(owned.record, 201, "{\"id\":\"abc\"}", "application/json")

    val third = service.begin(userId, "fp-key", "/tracker", "POST", bodyHash)
    assertTrue(third is BeginResult.Completed, "same fingerprint after completion must replay")
  }

  @Test
  fun sameKeyDifferentBodyIsKeyReused() {
    val userId = UUID.randomUUID()
    val first = service.begin(userId, "reuse-key", "/tracker", "POST", HashUtil.sha256("{\"a\":1}"))
    assertTrue(first is BeginResult.Owned)

    val second = service.begin(userId, "reuse-key", "/tracker", "POST", HashUtil.sha256("{\"a\":2}"))
    assertTrue(
      second is BeginResult.KeyReused,
      "same key with a different body must be a reuse error, never a replay",
    )
  }

  @Test
  fun sameKeyDifferentEndpointIsKeyReused() {
    val userId = UUID.randomUUID()
    val bodyHash = HashUtil.sha256("{\"a\":1}")
    val first = service.begin(userId, "reuse-key-2", "/tracker", "POST", bodyHash)
    assertTrue(first is BeginResult.Owned)

    val second = service.begin(userId, "reuse-key-2", "/jobs", "POST", bodyHash)
    assertTrue(
      second is BeginResult.KeyReused,
      "same key on a different endpoint must be a reuse error",
    )
  }

  @Test
  fun sameKeyDifferentMethodIsKeyReused() {
    val userId = UUID.randomUUID()
    val bodyHash = HashUtil.sha256("{\"a\":1}")
    val first = service.begin(userId, "reuse-key-3", "/tracker", "POST", bodyHash)
    assertTrue(first is BeginResult.Owned)

    val second = service.begin(userId, "reuse-key-3", "/tracker", "PUT", bodyHash)
    assertTrue(
      second is BeginResult.KeyReused,
      "same key with a different method must be a reuse error",
    )
  }

  @Test
  fun trailingSlashEndpointFingerprintsIdentically() {
    val userId = UUID.randomUUID()
    val bodyHash = HashUtil.sha256("{\"a\":1}")
    val first = service.begin(userId, "slash-key", "/tracker/", "POST", bodyHash)
    assertTrue(first is BeginResult.Owned)

    val second = service.begin(userId, "slash-key", "/tracker", "POST", bodyHash)
    assertTrue(
      second is BeginResult.InFlight,
      "/tracker and /tracker/ are the same endpoint for fingerprinting",
    )
  }

  @Test
  fun purgeDeletesOnlyRowsOlderThanSevenDays() {
    val userId = UUID.randomUUID()
    val old = (service.begin(userId, "old-key", "/tracker") as BeginResult.Owned).record
    // The fresh row must exist (and stay current) for the purge assertion below.
    (service.begin(userId, "fresh-key", "/tracker") as BeginResult.Owned).record

    // Age the old row past retention; the fresh row stays current.
    old.createdAt = Instant.now().minus(Duration.ofDays(8))
    keys.save(old)

    val deleted = service.purgeRowsOlderThan(Instant.now().minus(Duration.ofDays(7)))
    assertEquals(1, deleted, "only the row older than 7 days is purged")

    val retryOld = service.begin(userId, "old-key", "/tracker")
    assertTrue(retryOld is BeginResult.Owned, "a purged key can be owned again")
    val retryFresh = service.begin(userId, "fresh-key", "/tracker")
    assertTrue(retryFresh is BeginResult.InFlight, "the fresh row survives the purge")
  }
}
