package com.epitomejob.gateway.filter

import com.epitomejob.common.ApiError
import com.epitomejob.common.JwtValidator
import com.epitomejob.common.JwtValidator.JwtValidationException
import com.epitomejob.common.TraceConstants
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.filter.GatewayFilterChain
import org.springframework.cloud.gateway.filter.GlobalFilter
import org.springframework.core.Ordered
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.http.server.reactive.ServerHttpResponse
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets

/**
 * Global JWT authentication filter. Runs before routing (order -100, so it
 * also runs before the per-route `RequestRateLimiter`, which keys on
 * the user id this filter sets).
 *
 * - Paths under `/auth/` and `/actuator/` are public — no token needed.
 * - Every other route requires a valid Bearer access token: missing
 *   header, expired token, bad signature, malformed token, or a refresh
 *   token used as an API credential all return `401` with an
 *   [ApiError] body. Nothing is forwarded downstream on failure.
 * - On success the request is mutated: any client-supplied
 *   `X-User-*` headers are stripped first (spoof protection),
 *   then `X-User-Id` / `X-User-Email` / `X-User-Role`
 *   are set from the validated claims for the downstream service.
 */
@Component
class JwtAuthFilter(
  private val jwtValidator: JwtValidator,
) : GlobalFilter,
  Ordered {
  companion object {
    /** Paths that do not need a token. Ant-style, matched against the path. */
    private val PUBLIC_PATHS = listOf("/auth/**", "/actuator/**")

    private val MAPPER = ObjectMapper()

    private val log = LoggerFactory.getLogger(JwtAuthFilter::class.java)

    /** Characters in the trailing recursive-wildcard suffix stripped when matching a public prefix. */
    private const val ANT_RECURSIVE_SUFFIX_LENGTH = 3

    /** Runs before routing and before the RequestRateLimiter (order 0). */
    private const val FILTER_ORDER = -100

    /** Minimal Ant-style matcher for the two public patterns (no extra dep). */
    @JvmStatic
    fun matches(
      pattern: String,
      path: String,
    ): Boolean {
      if (pattern.endsWith("/**")) {
        val prefix = pattern.substring(0, pattern.length - ANT_RECURSIVE_SUFFIX_LENGTH)
        return path == prefix || path.startsWith("$prefix/")
      }
      return pattern == path
    }

    private fun messageFor(e: JwtValidationException): String =
      when (e.reason()) {
        JwtValidator.Reason.EXPIRED -> "Token has expired"
        JwtValidator.Reason.BAD_SIGNATURE -> "Token signature is invalid"
        JwtValidator.Reason.NOT_AN_ACCESS_TOKEN -> "Refresh tokens cannot be used as API credentials"
        JwtValidator.Reason.MALFORMED -> "Token is malformed"
      }

    private fun unauthorized(
      exchange: ServerWebExchange,
      message: String,
    ): Mono<Void> {
      val response: ServerHttpResponse = exchange.response
      response.statusCode = HttpStatus.UNAUTHORIZED
      response.headers.contentType = MediaType.APPLICATION_JSON
      val traceId = exchange.request.headers.getFirst(TraceConstants.REQUEST_ID_HEADER)
      val error = ApiError("UNAUTHORIZED", message, traceId)
      val bytes: ByteArray =
        try {
          MAPPER.writeValueAsBytes(error)
        } catch (e: JsonProcessingException) {
          // Serializing a three-field error body cannot realistically fail;
          // if it does, send a minimal hand-built body instead of a 500.
          log.warn("Could not serialize UNAUTHORIZED error body; sending a minimal fallback: {}", e.message)
          ("{\"code\":\"UNAUTHORIZED\",\"message\":\"$message\"}")
            .toByteArray(StandardCharsets.UTF_8)
        }
      return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)))
    }
  }

  override fun getOrder(): Int {
    // After TraceIdFilter (a WebFilter, runs first) and before routing and
    // before the RequestRateLimiter route filter (order 0).
    return FILTER_ORDER
  }

  override fun filter(
    exchange: ServerWebExchange,
    chain: GatewayFilterChain,
  ): Mono<Void> {
    val path = exchange.request.path.value()
    val token = bearerToken(exchange)
    return when {
      isPublic(path) -> {
        chain.filter(exchange)
      }

      token == null -> {
        unauthorized(exchange, "Missing or invalid Authorization header")
      }

      else -> {
        validateAndForward(exchange, chain, token)
      }
    }
  }

  /** The Bearer token, or null when the header is missing or not a Bearer token. */
  private fun bearerToken(exchange: ServerWebExchange): String? {
    val authHeader = exchange.request.headers.getFirst(TraceConstants.AUTHORIZATION_HEADER)
    return if (authHeader != null && authHeader.startsWith(TraceConstants.BEARER_PREFIX)) {
      authHeader.substring(TraceConstants.BEARER_PREFIX.length)
    } else {
      null
    }
  }

  private fun validateAndForward(
    exchange: ServerWebExchange,
    chain: GatewayFilterChain,
    token: String,
  ): Mono<Void> {
    val claims =
      try {
        jwtValidator.validate(token)
      } catch (e: JwtValidationException) {
        return unauthorized(exchange, messageFor(e))
      }
    val email = claims.email
    val role = claims.role
    val mutated: ServerHttpRequest =
      exchange.request
        .mutate()
        .headers { headers ->
          // Strip anything the client smuggled in, then set trusted values.
          headers.remove(TraceConstants.USER_ID_HEADER)
          headers.remove(TraceConstants.USER_EMAIL_HEADER)
          headers.remove(TraceConstants.USER_ROLE_HEADER)
          headers.set(TraceConstants.USER_ID_HEADER, claims.userId.toString())
          if (email != null) {
            headers.set(TraceConstants.USER_EMAIL_HEADER, email)
          }
          if (role != null) {
            headers.set(TraceConstants.USER_ROLE_HEADER, role)
          }
        }.build()
    return chain.filter(exchange.mutate().request(mutated).build())
  }

  private fun isPublic(path: String): Boolean = PUBLIC_PATHS.any { pattern -> matches(pattern, path) }
}
