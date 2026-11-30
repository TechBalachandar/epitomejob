package com.epitomejob.common.filter

import com.epitomejob.common.idempotency.IdempotencyService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Registers the IdempotencyKeyFilter with the embedded container.
 *
 * The filter itself is deliberately NOT a @Component: @WebMvcTest slices
 * auto-include every Filter bean, and the filter needs IdempotencyService
 * (@Service), which slices do not provide — a @Component filter broke
 * every controller test's context (UnsatisfiedDependencyException).
 * A FilterRegistrationBean in a @Configuration is not part of the web
 * slice, so controller tests stay clean, and the full app still gets
 * the filter at order 2 — after the security chain (-100) and after
 * TraceIdFilter (HIGHEST_PRECEDENCE), exactly as before.
 */
@Configuration
class IdempotencyFilterConfig {
  @Bean
  fun idempotencyKeyFilterRegistration(
    idempotency: IdempotencyService,
    mapper: ObjectMapper,
  ): FilterRegistrationBean<IdempotencyKeyFilter> {
    val registration = FilterRegistrationBean(IdempotencyKeyFilter(idempotency, mapper))
    registration.order = 2
    return registration
  }
}
