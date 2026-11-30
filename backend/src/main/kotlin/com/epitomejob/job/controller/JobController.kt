package com.epitomejob.job.controller

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.job.dto.JobDto
import com.epitomejob.job.dto.JobPageResponse
import com.epitomejob.job.service.JobSearchCriteria
import com.epitomejob.job.service.JobService
import org.springframework.data.domain.PageRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/jobs")
class JobController(
  private val service: JobService,
) {
  @GetMapping
  fun list(
    @ModelAttribute params: JobSearchParams,
  ): JobPageResponse = JobPageResponse.from(service.search(params.toCriteria()))

  @GetMapping("/{id}")
  fun getOne(
    @PathVariable id: UUID,
  ): JobDto = service.getJob(id)
}

/**
 * The GET /jobs query parameters, bound by Spring from the request
 * parameters by name. A form-backing object instead of seven loose
 * @RequestParams, so the controller takes one argument; the defaults match
 * the old @RequestParam defaultValues (page 0, size 20).
 */
class JobSearchParams {
  var query: String? = null
  var location: String? = null
  var workType: String? = null
  var sponsorsH1b: Boolean? = null
  var source: String? = null
  var page: Int = DEFAULT_PAGE
  var size: Int = DEFAULT_PAGE_SIZE

  fun toCriteria(): JobSearchCriteria {
    val safePage = maxOf(0, page)
    val safeSize = minOf(AppConstants.Job.MAX_PAGE_SIZE, maxOf(1, size))
    return JobSearchCriteria(
      query = query,
      location = location,
      workType = workType,
      sponsorsH1b = sponsorsH1b,
      source = source,
      pageable = PageRequest.of(safePage, safeSize),
    )
  }

  companion object {
    /** First page, matching the old @RequestParam defaultValue. */
    const val DEFAULT_PAGE = 0

    /** Page size, matching the old @RequestParam defaultValue. */
    const val DEFAULT_PAGE_SIZE = 20
  }
}
