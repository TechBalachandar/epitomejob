package com.epitomejob.resumebuilder.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.time.Duration

/**
 * Outbound clients. Both talk DIRECT to the service (same 5A decision as
 * agent-brain: the gateway fronts clients only). Timeouts are explicit so a
 * hung downstream fails fast instead of hanging the request thread.
 */
@Configuration
class RestClientConfig {
  companion object {
    /** Co-Pilot calls local Ollama; see the agentBrainRestClient doc. */
    private const val AGENT_BRAIN_READ_TIMEOUT_SECONDS = 120L

    /** Plain monolith calls: fail fast when the backend is down. */
    private const val BACKEND_READ_TIMEOUT_SECONDS = 10L

    /** TCP connect timeout for both outbound clients. */
    private const val CONNECT_TIMEOUT_SECONDS = 5L
  }

  @Bean
  fun agentBrainRestClient(
    @Value("\${app.agent-brain.url}") agentBrainUrl: String,
  ): RestClient {
    // 120s, matching the agent-brain Ollama timeout (120s) and the
    // backend's agent-brain read timeout (120s). A Co-Pilot generation
    // (e.g. 3-5 cover-letter options) calls local Ollama and takes far
    // longer than 30s on CPU — the old 30s read timeout fired first,
    // returned 502, and the gateway fallback 503 made Cover Letter
    // generation unusable.
    return restClient(agentBrainUrl, Duration.ofSeconds(AGENT_BRAIN_READ_TIMEOUT_SECONDS))
  }

  @Bean
  fun javaBackendRestClient(
    @Value("\${app.java-base-url}") javaBaseUrl: String,
  ): RestClient = restClient(javaBaseUrl, Duration.ofSeconds(BACKEND_READ_TIMEOUT_SECONDS))

  private fun restClient(
    baseUrl: String,
    readTimeout: Duration,
  ): RestClient {
    val factory = SimpleClientHttpRequestFactory()
    factory.setConnectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
    factory.setReadTimeout(readTimeout)
    return RestClient
      .builder()
      .baseUrl(baseUrl)
      .requestFactory(factory)
      .build()
  }
}
