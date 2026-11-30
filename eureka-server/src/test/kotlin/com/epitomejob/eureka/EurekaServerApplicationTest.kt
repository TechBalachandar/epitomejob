package com.epitomejob.eureka

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest

/** Smoke test: the Eureka server context loads (Mac build is the proof). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EurekaServerApplicationTest {
  @Test
  // The test passes iff the Spring context loads; the body is intentionally empty.
  @Suppress("EmptyFunctionBlock")
  fun contextLoads() {
  }
}
