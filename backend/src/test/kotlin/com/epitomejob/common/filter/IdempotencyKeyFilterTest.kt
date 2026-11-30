package com.epitomejob.common.filter

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.idempotency.BeginResult
import com.epitomejob.common.idempotency.IdempotencyKey
import com.epitomejob.common.idempotency.IdempotencyService
import com.epitomejob.common.util.HashUtil
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RestController
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * IdempotencyKeyFilter against a stub controller (no Spring context).
 * The stub counts executions, so "did not execute" is directly visible.
 */
@ExtendWith(MockitoExtension::class)
class IdempotencyKeyFilterTest {
  companion object {
    private val USER_ID: UUID = UUID.randomUUID()
  }

  @Mock
  private lateinit var idempotency: IdempotencyService

  private lateinit var stub: StubController
  private lateinit var mockMvc: MockMvc

  // NOT private: StubController.mode is public, and a public property
  // cannot expose a private type (Kotlin: "public property exposes its
  // private-in-class type").
  enum class Mode { OK, ERROR_500, THROW }

  @RestController
  class StubController {
    val calls = AtomicInteger(0)
    var mode: Mode = Mode.OK
    var lastBody: String? = null
    var lastRawBody: String? = null

    @RequestMapping(value = ["/test"], method = [RequestMethod.POST])
    fun post(
      @RequestBody(required = false) body: String?,
      request: jakarta.servlet.http.HttpServletRequest,
    ): ResponseEntity<String> {
      calls.incrementAndGet()
      lastBody = body
      lastRawBody = request.inputStream.readAllBytes().decodeToString()
      return when (mode) {
        Mode.OK -> ResponseEntity.ok("{\"ok\":true}")
        Mode.ERROR_500 -> ResponseEntity.status(500).body("{\"error\":true}")
        Mode.THROW -> error("boom")
      }
    }
  }

  @BeforeEach
  fun setup() {
    SecurityContextHolder.getContext().authentication =
      UsernamePasswordAuthenticationToken(USER_ID.toString(), null, listOf())
    stub = StubController()
    val filter = IdempotencyKeyFilter(idempotency, ObjectMapper())
    // addFilters is generic (<T extends B> T) and Kotlin cannot infer T
    // from the Filter argument — the type argument must be explicit.
    mockMvc =
      MockMvcBuilders
        .standaloneSetup(stub)
        .addFilters<StandaloneMockMvcBuilder>(filter)
        .build()
  }

  @AfterEach
  fun clearContext() {
    SecurityContextHolder.clearContext()
  }

  private fun record(key: String): IdempotencyKey = IdempotencyKey(USER_ID, key, "/test")

  @Test
  fun noKeyPassesThroughWithoutTouchingTheStore() {
    mockMvc
      .perform(post("/test"))
      .andExpect(status().isOk)

    assertEquals(1, stub.calls.get())
    verify(idempotency, never()).begin(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun getWithKeyPassesThrough() {
    mockMvc
      .perform(get("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isMethodNotAllowed) // stub has no GET; the point is the filter ignored it

    assertEquals(0, stub.calls.get())
    verify(idempotency, never()).begin(any(), any(), any(), any(), anyOrNull())
  }

  @Test
  fun firstPostExecutesAndStoresTheResponse() {
    val owned = record("k1")
    `when`(idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), anyOrNull()))
      .thenReturn(BeginResult.Owned(owned))

    mockMvc
      .perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isOk)

    assertEquals(1, stub.calls.get())
    verify(idempotency).complete(eq(owned), eq(200), eq("{\"ok\":true}"), anyOrNull())
  }

  @Test
  fun replayReturnsStoredResponseWithoutExecuting() {
    val stored =
      record("k1").apply {
        responseStatus = 201
        responseBody = "{\"id\":\"abc\"}"
        contentType = "application/json"
      }
    `when`(idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), anyOrNull()))
      .thenReturn(BeginResult.Completed(stored))

    mockMvc
      .perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isCreated)
      .andExpect(header().string(IdempotencyKeyFilter.REPLAYED_HEADER, "true"))
      .andExpect { result ->
        assertEquals("{\"id\":\"abc\"}", result.response.contentAsString)
      }

    assertEquals(0, stub.calls.get(), "a replay must not execute the handler")
  }

  @Test
  fun inFlightReturns409WithoutExecuting() {
    `when`(idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), anyOrNull()))
      .thenReturn(BeginResult.InFlight(record("k1")))

    mockMvc
      .perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isConflict)
      .andExpect { result ->
        assertTrue(
          result.response.contentAsString.contains(AppConstants.Errors.IDEMPOTENCY_IN_FLIGHT_CODE),
        )
      }

    assertEquals(0, stub.calls.get())
  }

  @Test
  fun fiveHundredDiscardsThePlaceholder() {
    stub.mode = Mode.ERROR_500
    val owned = record("k1")
    `when`(idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), anyOrNull()))
      .thenReturn(BeginResult.Owned(owned))

    mockMvc
      .perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isInternalServerError)

    verify(idempotency, never()).complete(any(), any(), anyOrNull(), anyOrNull())
    verify(idempotency).discard(eq(owned))
  }

  @Test
  fun handlerThrowDiscardsAndPropagates() {
    stub.mode = Mode.THROW
    val owned = record("k1")
    `when`(idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), anyOrNull()))
      .thenReturn(BeginResult.Owned(owned))

    assertThrows(Exception::class.java) {
      mockMvc.perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
    }

    verify(idempotency).discard(eq(owned))
  }

  @Test
  fun keyReusedReturns409WithoutExecuting() {
    `when`(idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), anyOrNull()))
      .thenReturn(BeginResult.KeyReused(record("k1")))

    mockMvc
      .perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isConflict)
      .andExpect { result ->
        assertTrue(
          result.response.contentAsString.contains(AppConstants.Errors.IDEMPOTENCY_KEY_REUSED_CODE),
        )
      }

    assertEquals(0, stub.calls.get(), "a reused key must not execute the handler")
  }

  @Test
  fun bodyHashIsPassedToBeginAndBodyStillReachesHandler() {
    val body = "{\"a\":1}"
    val owned = record("k1")
    `when`(
      idempotency.begin(eq(USER_ID), eq("k1"), eq("/test"), eq("POST"), eq(HashUtil.sha256(body))),
    ).thenReturn(BeginResult.Owned(owned))

    mockMvc
      .perform(
        post("/test")
          .header(IdempotencyKeyFilter.HEADER, "k1")
          .contentType("application/json")
          .content(body),
      ).andExpect(status().isOk)

    assertEquals(1, stub.calls.get())
    assertEquals(body, stub.lastBody, "the cached request must still deliver the body downstream")
    assertEquals(body, stub.lastRawBody, "the body must be re-readable downstream")
    verify(idempotency).complete(eq(owned), eq(200), eq("{\"ok\":true}"), anyOrNull())
  }

  @Test
  fun unauthenticatedPostPassesThrough() {
    SecurityContextHolder.clearContext()

    mockMvc
      .perform(post("/test").header(IdempotencyKeyFilter.HEADER, "k1"))
      .andExpect(status().isOk)

    assertEquals(1, stub.calls.get())
    verify(idempotency, never()).begin(any(), any(), any(), any(), anyOrNull())
  }
}
