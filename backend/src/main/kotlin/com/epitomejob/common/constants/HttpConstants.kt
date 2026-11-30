package com.epitomejob.common.constants

/**
 * HTTP / tracing constants.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Http] re-exports them one-for-one
 * so every existing `AppConstants.Http.*` reference — including uses in
 * annotations — keeps compiling unchanged.
 */
object HttpConstants {
  const val REQUEST_ID_HEADER = "X-Request-Id"
  const val REQUEST_ID_MDC_KEY = "requestId"
  const val AUTHORIZATION_HEADER = "Authorization"
  const val BEARER_PREFIX = "Bearer "
}
