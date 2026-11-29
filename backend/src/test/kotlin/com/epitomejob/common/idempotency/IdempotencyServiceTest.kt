package com.epitomejob.common.idempotency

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
    val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("pgvector/pgvector:pg16")
      .withDatabaseName("epitomejob")
      .withUsername("epitomejob")
      .withPassword("epitomejob-dev")

    @Container
    @JvmStatic
    val rustfs: GenericContainer<*> = GenericContainer("rustfs/rustfs:1.0.1")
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
    val futures = (1..2).map {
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
}
