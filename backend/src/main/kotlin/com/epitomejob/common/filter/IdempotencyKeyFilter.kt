package com.epitomejob.common.filter

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.common.exception.ApiError
import com.epitomejob.common.idempotency.BeginResult
import com.epitomejob.common.idempotency.IdempotencyKey
import com.epitomejob.common.idempotency.IdempotencyService
import com.epitomejob.common.util.SecurityUtil
import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.http.HttpStatus
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingResponseWrapper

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
 * - 2xx–4xx responses are stored (a 400 is deterministic — replaying it
 *   is correct); 5xx and thrown exceptions discard the placeholder so a
 *   retry re-executes.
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
class IdempotencyKeyFilter(
  private val idempotency: IdempotencyService,
  private val mapper: ObjectMapper
) : OncePerRequestFilter() {

  private val log = LoggerFactory.getLogger(IdempotencyKeyFilter::class.java)

  override fun doFilterInternal(
    request: HttpServletRequest,
    response: HttpServletResponse,
    chain: FilterChain
  ) {
    val key = request.getHeader(HEADER)
    if (!"POST".equals(request.method, ignoreCase = true)
      || key.isNullOrBlank() || key.length > MAX_KEY_LENGTH
    ) {
      chain.doFilter(request, response)
      return
    }
    val userId = runCatching { SecurityUtil.currentUserId() }.getOrNull() ?: run {
      chain.doFilter(request, response)
      return
    }
    when (val begin = idempotency.begin(userId, key, request.requestURI)) {
      is BeginResult.Completed -> replay(response, begin.record)
      is BeginResult.InFlight -> reject(response)
      is BeginResult.Owned -> executeAndStore(request, response, chain, begin.record)
    }
  }

  private fun executeAndStore(
    request: HttpServletRequest,
    response: HttpServletResponse,
    chain: FilterChain,
    record: IdempotencyKey
  ) {
    val cached = ContentCachingResponseWrapper(response)
    try {
      chain.doFilter(request, cached)
    } catch (e: Exception) {
      idempotency.discard(record)
      throw e
    }
    val status = cached.status
    if (status in 200..499) {
      idempotency.complete(
        record, status, cached.contentAsByteArray.decodeToString(), cached.contentType
      )
    } else {
      // 5xx (or anything else): do not store — the client may retry.
      idempotency.discard(record)
    }
    cached.copyBodyToResponse()
  }

  private fun replay(response: HttpServletResponse, record: IdempotencyKey) {
    response.status = record.responseStatus ?: HttpStatus.OK.value()
    record.contentType?.let { response.contentType = it }
    response.setHeader(REPLAYED_HEADER, "true")
    record.responseBody?.let { response.outputStream.write(it.toByteArray(Charsets.UTF_8)) }
    log.debug("Replaying stored response for {} {}", record.endpoint, record.idempotencyKey)
  }

  private fun reject(response: HttpServletResponse) {
    response.status = HttpStatus.CONFLICT.value()
    response.contentType = "application/json"
    val body = ApiError(
      AppConstants.Errors.IDEMPOTENCY_IN_FLIGHT_CODE,
      AppConstants.Errors.IDEMPOTENCY_IN_FLIGHT,
      MDC.get(AppConstants.Http.TRACE_ID_MDC_KEY)
    )
    response.outputStream.write(mapper.writeValueAsBytes(body))
  }

  companion object {
    const val HEADER = "Idempotency-Key"
    const val REPLAYED_HEADER = "Idempotency-Replayed"
    const val MAX_KEY_LENGTH = 255
  }
}
