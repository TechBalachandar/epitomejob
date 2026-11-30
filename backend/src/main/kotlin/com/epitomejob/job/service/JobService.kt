package com.epitomejob.job.service

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.job.dto.JobDto
import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.data.domain.Page
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.client.RestClientException
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

@Service
class JobService(
  private val jobs: JobRepository,
  private val provider: JobProvider,
  // Nullable so the cache can stay off (tests, or a deployment without
  // Redis): search() then behaves exactly as before this change.
  private val searchCache: JobSearchCache? = null,
) {
  private val log = LoggerFactory.getLogger(JobService::class.java)

  @Transactional(readOnly = true)
  fun search(criteria: JobSearchCriteria): Page<JobDto> {
    val loader = { load(criteria) }
    return searchCache?.search(criteria, loader) ?: loader()
  }

  /** Provider first, seed fallback on any failure. Uncached path. */
  private fun load(criteria: JobSearchCriteria): Page<JobDto> {
    val results =
      try {
        provider.search(criteria)
      } catch (e: IllegalStateException) {
        fallback(criteria, e)
      } catch (e: IllegalArgumentException) {
        fallback(criteria, e)
      } catch (e: RestClientException) {
        fallback(criteria, e)
      } catch (e: DataAccessException) {
        fallback(criteria, e)
      }
    return results.map { JobDto.from(it) }
  }

  /**
   * The provider failure modes, each caught separately: the live provider
   * throws IllegalStateException (Adzuna env vars missing, unparseable
   * response) and RestClientException (HTTP failures), a Job fails
   * validation with IllegalArgumentException, and the seed read fails
   * with DataAccessException. Any of them falls back to the seeded jobs —
   * a live provider failure must never blank the Jobs page. The exception
   * message is safe to log — AdzunaJobProvider strips the request URL
   * (which carries the app id/key) from its messages.
   */
  private fun fallback(
    criteria: JobSearchCriteria,
    e: RuntimeException,
  ): Page<Job> {
    log.warn("Job provider search failed; falling back to seeded jobs: {}", e.message, e)
    return SeedJobProvider(jobs).search(criteria)
  }

  @Transactional(readOnly = true)
  fun getJob(id: UUID): JobDto = JobDto.from(findJob(id))

  @Transactional(readOnly = true)
  fun findJob(id: UUID): Job =
    jobs
      .findById(id)
      .orElseThrow {
        ResponseStatusException(HttpStatus.NOT_FOUND, AppConstants.Errors.JOB_NOT_FOUND)
      }
}
