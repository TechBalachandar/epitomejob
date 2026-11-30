package com.epitomejob.coach.service

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.http.HttpStatus
import org.springframework.web.client.RestClient
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Gate 3 correlation: AgentBrainClient forwards the inbound request's
 * X-Request-Id (TraceIdFilter put it in the MDC as `requestId`) to the
 * agent-brain, so the id is the same end to end. The client reads the
 * MDC itself — its 3-arg signature is unchanged, so CoachService
 * callers and their mocks are unaffected.
 *
 * Same in-process JDK HttpServer stub style as AgentBrainClientTest —
 * real HTTP, no mocks.
 */
class AgentBrainClientRequestIdTest {
  companion object {
    private val USER_ID: UUID = UUID.randomUUID()
    private const val AGENT_BODY =
      "{\"reply\":\"hi\",\"citations\":[],\"actions\":[],\"specialistsUsed\":[\"matching\"]}"
  }

  private lateinit var server: HttpServer
  private lateinit var client: AgentBrainClient

  private fun start() {
    server = HttpServer.create(InetSocketAddress(0), 0)
    val port = server.address.port
    client =
      AgentBrainClient(
        RestClient.builder().baseUrl("http://localhost:$port").build(),
      )
    server.start()
  }

  @AfterEach
  fun tearDown() {
    MDC.clear()
    if (::server.isInitialized) server.stop(0)
  }

  @Test
  fun chatForwardsMdcRequestIdAsRequestIdHeader() {
    val seenRequestId = AtomicReference<String?>()
    start()
    server.createContext("/chat") { exchange ->
      seenRequestId.set(exchange.requestHeaders.getFirst("X-Request-Id"))
      exchange.requestBody.readAllBytes()
      val bytes = AGENT_BODY.toByteArray(StandardCharsets.UTF_8)
      exchange.responseHeaders.set("Content-Type", "application/json")
      exchange.sendResponseHeaders(200, bytes.size.toLong())
      exchange.responseBody.use { out -> out.write(bytes) }
    }
    MDC.put("requestId", "trace-abc-123")

    val response = client.chat("find me a job", USER_ID, "Bearer <redacted>")

    assertEquals(HttpStatus.OK, response.statusCode)
    assertEquals("trace-abc-123", seenRequestId.get())
  }

  @Test
  fun chatOmitsRequestIdHeaderWhenNoMdcRequestId() {
    val seenRequestId = AtomicReference<String?>()
    start()
    server.createContext("/chat") { exchange ->
      seenRequestId.set(exchange.requestHeaders.getFirst("X-Request-Id"))
      exchange.requestBody.readAllBytes()
      val bytes = AGENT_BODY.toByteArray(StandardCharsets.UTF_8)
      exchange.responseHeaders.set("Content-Type", "application/json")
      exchange.sendResponseHeaders(200, bytes.size.toLong())
      exchange.responseBody.use { out -> out.write(bytes) }
    }
    // No MDC value: the client must not invent a header — agent-brain
    // generates the id when neither header nor body carries one.
    val response = client.chat("hi", USER_ID, "Bearer <redacted>")

    assertEquals(HttpStatus.OK, response.statusCode)
    assertNull(seenRequestId.get())
  }

  @Test
  fun chatOmitsRequestIdHeaderWhenMdcRequestIdIsBlank() {
    val seenRequestId = AtomicReference<String?>()
    start()
    server.createContext("/chat") { exchange ->
      seenRequestId.set(exchange.requestHeaders.getFirst("X-Request-Id"))
      exchange.requestBody.readAllBytes()
      val bytes = AGENT_BODY.toByteArray(StandardCharsets.UTF_8)
      exchange.responseHeaders.set("Content-Type", "application/json")
      exchange.sendResponseHeaders(200, bytes.size.toLong())
      exchange.responseBody.use { out -> out.write(bytes) }
    }
    MDC.put("requestId", "   ")

    val response = client.chat("hi", USER_ID, "Bearer <redacted>")

    assertEquals(HttpStatus.OK, response.statusCode)
    assertNull(seenRequestId.get())
  }
}
