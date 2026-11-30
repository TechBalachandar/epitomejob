package com.epitomejob.integration

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.client.TestRestTemplate
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Gate 3 cross-service contract tests, LIVE: the backend against a stub
 * agent-brain over real HTTP.
 *
 * What is pinned (the contract the Python contract tests can only pin
 * by reading source): the SAME X-Request-Id travels the whole hop —
 * the client sends one to the backend, TraceIdFilter echoes it on the
 * response AND puts it in the MDC, AgentBrainClient forwards that MDC
 * id to the agent-brain, and the agent-brain's reply comes back
 * verbatim. When the client sends none, the backend generates one and
 * the generated id is what the agent-brain sees (not a second,
 * different id invented downstream).
 *
 * NOT runnable on a VM without Docker: Postgres + RustFS run in
 * Testcontainers, exactly like GateJourneyIT. In CI this class plugs
 * into the integration-gate job:
 *   -Dit.test=GateJourneyIT,ContractIT
 * (see the CONTRACT-TEST HOME comment in .github/workflows/ci.yml).
 * The stub agent-brain is an in-process JDK HttpServer — no extra
 * dependency, no extra container.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ContractIT {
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

    /** What the stub agent-brain last saw (reset at the start of each test). */
    private val seenRequestId = AtomicReference<String?>()
    private val seenBody = AtomicReference<String>()

    private const val AGENT_BODY =
      "{\"reply\":\"hi from the stub\",\"citations\":[],\"actions\":[],\"specialistsUsed\":[\"matching\"]}"

    /**
     * Stub agent-brain: started when the companion object loads — i.e.
     * before Spring builds the AgentBrainConfig RestClient bean — so the
     * `app.agent-brain.url` dynamic property below can point at it.
     * Returns the canned chat body verbatim and records the request id
     * and body the backend sent.
     */
    private val agentBrainStub: HttpServer =
      HttpServer.create(InetSocketAddress(0), 0).also { server ->
        server.createContext("/chat") { exchange ->
          seenRequestId.set(exchange.requestHeaders.getFirst("X-Request-Id"))
          seenBody.set(String(exchange.requestBody.readAllBytes(), StandardCharsets.UTF_8))
          val bytes = AGENT_BODY.toByteArray(StandardCharsets.UTF_8)
          exchange.responseHeaders.set("Content-Type", "application/json")
          exchange.sendResponseHeaders(200, bytes.size.toLong())
          exchange.responseBody.use { out -> out.write(bytes) }
        }
        server.start()
      }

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
      registry.add("app.agent-brain.url") { "http://localhost:${agentBrainStub.address.port}" }
    }
  }

  @Autowired
  private lateinit var rest: TestRestTemplate

  private fun jsonHeaders(): HttpHeaders {
    val headers = HttpHeaders()
    headers.contentType = MediaType.APPLICATION_JSON
    return headers
  }

  private fun bearer(token: String): HttpHeaders {
    val headers = jsonHeaders()
    headers.setBearerAuth(token)
    return headers
  }

  private fun registerAndLogin(): String {
    val email = "contract-" + UUID.randomUUID() + "@example.com"
    val register =
      rest.postForEntity(
        "/auth/register",
        HttpEntity(
          mapOf("email" to email, "fullName" to "Contract User", "password" to "Passw0rd!"),
          jsonHeaders(),
        ),
        Map::class.java,
      )
    assertEquals(HttpStatus.CREATED, register.statusCode)
    val token = register.body?.get("accessToken") as String?
    assertNotNull(token)
    return token as String
  }

  private fun postChat(
    token: String,
    requestId: String?,
  ): org.springframework.http.ResponseEntity<String> {
    val headers = bearer(token)
    requestId?.let { headers.set("X-Request-Id", it) }
    return rest.postForEntity(
      "/coach/chat",
      HttpEntity(mapOf("message" to "find me a job"), headers),
      String::class.java,
    )
  }

  @Test
  fun coachChatForwardsIncomingRequestIdToAgentBrain() {
    seenRequestId.set(null)
    seenBody.set(null)
    val token = registerAndLogin()

    val response = postChat(token, "contract-123")

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals(AGENT_BODY, response.body)
    // The stub agent-brain saw the client's id, not a backend-invented one.
    assertEquals("contract-123", seenRequestId.get())
    assertTrue(
      seenBody.get().contains("\"message\":\"find me a job\""),
      "outbound body must carry the message, was: " + seenBody.get(),
    )
    assertTrue(
      seenBody.get().contains("\"userId\":\""),
      "outbound body must carry the authenticated user id, was: " + seenBody.get(),
    )
    // And the backend echoed the same id on its own response.
    assertEquals("contract-123", response.headers.getFirst("X-Request-Id"))
  }

  @Test
  fun coachChatGeneratesOneRequestIdAndForwardsIt() {
    seenRequestId.set(null)
    val token = registerAndLogin()

    val response = postChat(token, null)

    assertEquals(HttpStatus.OK, response.statusCode)
    val echoed = response.headers.getFirst("X-Request-Id")
    assertNotNull(echoed, "backend must echo a generated X-Request-Id")
    assertTrue(
      echoed!!.matches(
        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".toRegex(),
      ),
      "generated id must be a UUID, was: $echoed",
    )
    // The agent-brain saw that same generated id — one id end to end,
    // not one per hop.
    assertEquals(echoed, seenRequestId.get())
  }

  @Test
  fun publicEndpointEchoesIncomingRequestId() {
    val headers = HttpHeaders()
    headers.set("X-Request-Id", "health-1")
    val response =
      rest.exchange(
        "/actuator/health",
        HttpMethod.GET,
        HttpEntity<Void>(headers),
        Map::class.java,
      )

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals("health-1", response.headers.getFirst("X-Request-Id"))
  }
}
