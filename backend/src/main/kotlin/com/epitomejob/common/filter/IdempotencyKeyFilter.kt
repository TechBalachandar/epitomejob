package com.epitomejob.common.filter

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.exception.ApiError
import com.epitomejob.common.idempotency.BeginResult
import com.epitomejob.common.idempotency.IdempotencyKey
import com.epitomejob.common.idempotency.IdempotencyService
import com.epitomejob.common.util.SecurityUtil
import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletException
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.http.HttpStatus
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingResponseWrapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStreamReader

/**
 * Idempotency-Key on creation POSTs (System Design p.5). A client that
 * retries a POST (double-click, flaky network, gateway retry) sends the
 * same `Idempotency-Key` header; the first attempt's response is stored
 * and replayed instead of executing the request twice — no duplicate
 * tracker entries, no double charges.
 *
 * - No key, a blank key, or a key over 255 chars: pass through
 *   (idempotency is opt-in per request; a malformed key must not break
 *   the request).
 * - Unauthenticated POSTs (register, login — no user id yet): pass
 *   through. Those endpoints are protected by their own uniqueness
 *   constraints (email is unique; a duplicate register is a 409).
 * - Same key, completed: replay the stored status + body, with an
 *   `Idempotency-Replayed: true` header.
 * - Same key, still in flight: 409 `IDEMPOTENCY_IN_FLIGHT` — the client
 *   waits and retries, it must not start a second execution.
 * - Same key, different request (method, endpoint or body — the stored
 *   fingerprint differs): 409 `IDEMPOTENCY_KEY_REUSED`. The key is
 *   scoped to one request; reusing it for another request is a client
 *   error, never a replay.
 * - 2xx–4xx responses are stored (a 400 is deterministic — replaying it
 *   is correct); 5xx and thrown exceptions discard the placeholder so a
 *   retry re-executes.
 *
 * The request body is read (and cached) before `begin`, so the
 * fingerprint covers the body the handler will see; the cached wrapper
 * replays those bytes downstream, so the controller reads the body
 * exactly as sent.
 *
 * Runs after the security filter chain (order -100), so the user id is
 * available, and after TraceIdFilter (HIGHEST_PRECEDENCE).
 *
 * NOT a @Component: @WebMvcTest slices auto-include every Filter bean,
 * and this filter needs IdempotencyService (@Service), which slices do
 * not provide — making it a @Component broke every controller test's
 * context. It is registered instead by [IdempotencyFilterConfig] via a
 * FilterRegistrationBean (order 2), which the web slice does not load.
 */
private const val CACHEABLE_STATUS_MIN = 200
private const val CACHEABLE_STATUS_MAX = 499

class IdempotencyKeyFilter(
  private val idempotency: IdempotencyService,
  private val mapper: ObjectMapper,
) : OncePerRequestFilter() {
  private val log = LoggerFactory.getLogger(IdempotencyKeyFilter::class.java)

  override fun doFilterInternal(
    request: HttpServletRequest,
    response: HttpServletResponse,
    chain: FilterChain,
  ) {
    val key = request.getHeader(HEADER)
    if (!"POST".equals(request.method, ignoreCase = true) ||
      key.isNullOrBlank() || key.length > MAX_KEY_LENGTH
    ) {
      chain.doFilter(request, response)
      return
    }
    val userId =
      runCatching { SecurityUtil.currentUserId() }.getOrNull() ?: run {
        chain.doFilter(request, response)
        return
      }
    // Read (and cache) the body before begin: the fingerprint must cover
    // exactly the bytes the handler will see. The wrapper reads the body
    // eagerly and serves a fresh stream per read, so the controller is
    // unaffected (ContentCachingRequestWrapper cannot do this — its input
    // stream is single-use, so pre-reading would starve the controller).
    val cachedRequest = CachedBodyRequestWrapper(request)
    val bodyHash = IdempotencyService.bodyHash(cachedRequest.body)
    when (val begin = idempotency.begin(userId, key, request.requestURI, request.method, bodyHash)) {
      is BeginResult.Completed -> {
        replay(response, begin.record)
      }

      is BeginResult.InFlight -> {
        reject(
          response,
          AppConstants.Errors.IDEMPOTENCY_IN_FLIGHT_CODE,
          AppConstants.Errors.IDEMPOTENCY_IN_FLIGHT,
        )
      }

      is BeginResult.KeyReused -> {
        reject(
          response,
          AppConstants.Errors.IDEMPOTENCY_KEY_REUSED_CODE,
          AppConstants.Errors.IDEMPOTENCY_KEY_REUSED,
        )
      }

      is BeginResult.Owned -> {
        executeAndStore(cachedRequest, response, chain, begin.record)
      }
    }
  }

  private fun executeAndStore(
    request: HttpServletRequest,
    response: HttpServletResponse,
    chain: FilterChain,
    record: IdempotencyKey,
  ) {
    val cached = ContentCachingResponseWrapper(response)
    try {
      chain.doFilter(request, cached)
    } catch (e: ServletException) {
      // A downstream failure discards the placeholder so a retry re-executes.
      idempotency.discard(record)
      throw e
    } catch (e: IOException) {
      idempotency.discard(record)
      throw e
    }
    val status = cached.status
    if (status in CACHEABLE_STATUS_MIN..CACHEABLE_STATUS_MAX) {
      idempotency.complete(
        record,
        status,
        cached.contentAsByteArray.decodeToString(),
        cached.contentType,
      )
    } else {
      // 5xx (or anything else): do not store — the client may retry.
      idempotency.discard(record)
    }
    cached.copyBodyToResponse()
  }

  private fun replay(
    response: HttpServletResponse,
    record: IdempotencyKey,
  ) {
    response.status = record.responseStatus ?: HttpStatus.OK.value()
    record.contentType?.let { response.contentType = it }
    response.setHeader(REPLAYED_HEADER, "true")
    record.responseBody?.let { response.outputStream.write(it.toByteArray(Charsets.UTF_8)) }
    log.debug("Replaying stored response for {} {}", record.endpoint, record.idempotencyKey)
  }

  private fun reject(
    response: HttpServletResponse,
    code: String,
    message: String,
  ) {
    response.status = HttpStatus.CONFLICT.value()
    response.contentType = "application/json"
    val body =
      ApiError(
        code,
        message,
        MDC.get(AppConstants.Http.REQUEST_ID_MDC_KEY),
      )
    response.outputStream.write(mapper.writeValueAsBytes(body))
  }

  companion object {
    const val HEADER = "Idempotency-Key"
    const val REPLAYED_HEADER = "Idempotency-Replayed"
    const val MAX_KEY_LENGTH = 255
  }
}

/**
 * Eagerly caches the request body so it can be hashed before the handler
 * runs AND read again downstream. [ContentCachingRequestWrapper] cannot do
 * this: its input stream is single-use — once the filter reads it, the
 * controller's read returns EOF. This wrapper serves a fresh stream over
 * the cached bytes on every [getInputStream]/[getReader] call.
 * Creation POST bodies here are small JSON payloads, so holding the bytes
 * in memory is fine.
 */
private class CachedBodyRequestWrapper(
  request: HttpServletRequest,
) : HttpServletRequestWrapper(request) {
  val body: ByteArray = request.inputStream.readAllBytes()

  override fun getInputStream(): ServletInputStream {
    val bytes = ByteArrayInputStream(body)
    return object : ServletInputStream() {
      override fun read(): Int = bytes.read()

      override fun isFinished(): Boolean = bytes.available() == 0

      override fun isReady(): Boolean = true

      override fun setReadListener(readListener: ReadListener): Unit =
        throw UnsupportedOperationException("Async read is not supported")
    }
  }

  override fun getReader(): BufferedReader {
    val encoding = characterEncoding ?: Charsets.UTF_8.name()
    return BufferedReader(InputStreamReader(ByteArrayInputStream(body), encoding))
  }
}
