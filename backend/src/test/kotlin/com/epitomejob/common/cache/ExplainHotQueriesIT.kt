package com.epitomejob.common.cache

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.Connection
import java.sql.Statement
import javax.sql.DataSource

/**
 * EXPLAIN-based index check (System Design p.3). The three hot
 * point-lookups must be served by their indexes; the two full scans
 * (findAll with no predicate) are correct as Seq Scans and must stay
 * that way — there is no index that could serve them.
 *
 * The indexed queries run with `enable_seqscan = off` on a dedicated
 * connection: on the near-empty tables of a fresh migration the planner
 * would otherwise pick a Seq Scan purely on cost, and the gate would
 * flap. What this proves is the index EXISTS and CAN serve the query —
 * if an index is dropped or a query stops matching it, the planner falls
 * back to Seq Scan even with seqscan off, and the assertion fails.
 * The setting is connection-scoped (SET on a connection taken from the
 * pool and closed right after), so it cannot leak into other tests.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ExplainHotQueriesIT {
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
  private lateinit var dataSource: DataSource

  @Autowired
  private lateinit var jdbc: JdbcTemplate

  @BeforeEach
  fun analyze() {
    // Real stats for the planner (the full-scan assertions especially
    // depend on the seeded job rows being visible to the planner).
    jdbc.execute("ANALYZE")
  }

  /** Runs EXPLAIN (ANALYZE, BUFFERS) and returns the whole plan as text. */
  private fun explain(
    sql: String,
    disableSeqScan: Boolean,
  ): String {
    dataSource.connection.use { conn ->
      return explainOnConnection(conn, sql, disableSeqScan)
    }
  }

  /** Runs the EXPLAIN on one connection, resetting the seqscan setting after. */
  private fun explainOnConnection(
    conn: Connection,
    sql: String,
    disableSeqScan: Boolean,
  ): String {
    conn.createStatement().use { stmt ->
      try {
        if (disableSeqScan) stmt.execute("SET enable_seqscan = off")
        return runExplain(stmt, sql)
      } finally {
        // The connection returns to the pool: reset the setting so it
        // cannot leak into another test's plan.
        if (disableSeqScan) stmt.execute("RESET enable_seqscan")
      }
    }
  }

  /** Runs the EXPLAIN and returns the whole plan as text. */
  private fun runExplain(
    stmt: Statement,
    sql: String,
  ): String {
    val plan = StringBuilder()
    stmt.executeQuery("EXPLAIN (ANALYZE, BUFFERS) $sql").use { rs ->
      while (rs.next()) plan.append(rs.getString(1)).append('\n')
    }
    return plan.toString()
  }

  @Test
  fun trackerListUsesUserIndex() {
    val plan =
      explain(
        "SELECT * FROM tracker.entries WHERE user_id = '00000000-0000-4000-8000-000000000001' ORDER BY created_at DESC",
        disableSeqScan = true,
      )
    assertTrue(
      plan.contains("Index Scan using idx_tracker_user"),
      "tracker list must use idx_tracker_user; plan was:\n$plan",
    )
  }

  @Test
  fun pendingApprovalsUseUserStatusIndex() {
    val plan =
      explain(
        "SELECT * FROM coach.approvals WHERE user_id = '00000000-0000-4000-8000-000000000001' AND status = 'PENDING' ORDER BY expires_at ASC",
        disableSeqScan = true,
      )
    assertTrue(
      plan.contains("Index Scan using idx_approvals_user_status"),
      "pending approvals must use idx_approvals_user_status; plan was:\n$plan",
    )
  }

  @Test
  fun notificationListUsesUserIndex() {
    val plan =
      explain(
        "SELECT * FROM notification.notifications WHERE user_id = '00000000-0000-4000-8000-000000000001' ORDER BY created_at DESC LIMIT 20",
        disableSeqScan = true,
      )
    assertTrue(
      plan.contains("Index Scan using idx_notifications_user"),
      "notification list must use idx_notifications_user; plan was:\n$plan",
    )
  }

  @Test
  fun jobListFullScanIsExpected() {
    val plan = explain("SELECT * FROM job.jobs", disableSeqScan = false)
    assertTrue(
      plan.contains("Seq Scan on jobs"),
      "job findAll has no predicate — a Seq Scan is the correct plan; plan was:\n$plan",
    )
  }

  @Test
  fun matchListFullScanIsExpected() {
    // Matching scores every job (MatchingService.matchesForMe calls
    // jobs.findAll()): a Seq Scan is the correct plan here too.
    val plan = explain("SELECT * FROM job.jobs", disableSeqScan = false)
    assertTrue(
      plan.contains("Seq Scan on jobs"),
      "match scoring scans all jobs — a Seq Scan is the correct plan; plan was:\n$plan",
    )
  }
}
