package com.epitomejob.job.service

import org.springframework.data.domain.Pageable

/**
 * The GET /jobs filter set, as one value. The same filters travel from
 * the controller through [JobService], [JobSearchCache] and [JobProvider],
 * so they are carried as a single object instead of six loose parameters
 * (query, location, workType, sponsorsH1b, source, pageable) at every layer.
 */
data class JobSearchCriteria(
  val query: String? = null,
  val location: String? = null,
  val workType: String? = null,
  val sponsorsH1b: Boolean? = null,
  val source: String? = null,
  val pageable: Pageable,
)
