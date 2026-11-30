package com.epitomejob.common.security

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.identity.service.JwtService
import io.jsonwebtoken.JwtException
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/** Parses the Bearer token (if present) and sets the authentication. */
@Component
class JwtAuthFilter(
  private val jwt: JwtService,
) : OncePerRequestFilter() {
  private val log = LoggerFactory.getLogger(JwtAuthFilter::class.java)

  override fun doFilterInternal(
    req: HttpServletRequest,
    res: HttpServletResponse,
    chain: FilterChain,
  ) {
    val header = req.getHeader(AppConstants.Http.AUTHORIZATION_HEADER)
    if (header != null && header.startsWith(AppConstants.Http.BEARER_PREFIX)) {
      authenticate(header)
    }
    chain.doFilter(req, res)
  }

  private fun authenticate(header: String) {
    // An empty token ("Bearer ") parses as IllegalArgumentException, not
    // a JwtException — treat it as unauthenticated like any bad token.
    val token = header.substring(AppConstants.Http.BEARER_PREFIX.length)
    if (token.isBlank()) {
      return
    }
    try {
      val claims = jwt.parse(token)
      // F3: a refresh token is a valid JWT with a subject, but it is NOT
      // an API credential. Reject it exactly like the gateway's
      // JwtValidator does (NOT_AN_ACCESS_TOKEN): leave the request
      // unauthenticated; SecurityConfig returns 401. Only the "refresh"
      // type is rejected — access tokens minted before the type claim
      // was added carry no type and are still accepted (they expire
      // in 15 min), so the gateway and the backend accept the same set.
      if (AppConstants.Security.TOKEN_TYPE_REFRESH ==
        claims.get(AppConstants.Security.CLAIM_TYPE, String::class.java)
      ) {
        SecurityContextHolder.clearContext()
      } else {
        val role = claims.get(AppConstants.Security.CLAIM_ROLE, String::class.java)
        val auth =
          UsernamePasswordAuthenticationToken(
            claims.subject,
            null,
            if (role == null) emptyList() else listOf(SimpleGrantedAuthority(role)),
          )
        SecurityContextHolder.getContext().authentication = auth
      }
    } catch (e: JwtException) {
      // Invalid token: leave the request unauthenticated; SecurityConfig returns 401.
      log.debug("Rejecting request with an invalid token: {}", e.message)
      SecurityContextHolder.clearContext()
    }
  }
}
