package com.epitomejob.job.service

import com.epitomejob.job.model.Job
import com.epitomejob.job.repository.JobRepository
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.transaction.annotation.Transactional

/** Default provider (W2 contract §8): reads the seeded `job.jobs` table.
 * Open so Spring can create the CGLIB proxy for @Transactional: this class
 * is instantiated by a @Bean method (no stereotype annotation), so the
 * kotlin-spring all-open plugin does not open it. */
open class SeedJobProvider(
  private val jobs: JobRepository,
) : JobProvider {
  @Transactional(readOnly = true)
  override fun search(criteria: JobSearchCriteria): Page<Job> {
    val filtered =
      jobs
        .findAll()
        .filter { matchesQuery(it, criteria.query) }
        .filter { matchesLocation(it, criteria.location) }
        .filter { matchesWorkType(it, criteria.workType) }
        .filter { matchesSponsorship(it, criteria.sponsorsH1b) }
        .filter { matchesSource(it, criteria.source) }
        // Newest first; postedAt is non-null, so the Java nullsLast comparator
        // is a no-op here.
        .sortedByDescending { it.postedAt }
    val total = filtered.size
    val from = minOf(criteria.pageable.offset.toInt(), total)
    val to = minOf(from + criteria.pageable.pageSize, total)
    return PageImpl(filtered.subList(from, to), criteria.pageable, total.toLong())
  }

  private fun matchesQuery(
    job: Job,
    query: String?,
  ): Boolean {
    if (query.isNullOrBlank()) {
      return true
    }
    val needle = query.lowercase()
    return contains(job.title, needle) ||
      contains(job.company, needle) ||
      contains(job.summary, needle)
  }

  private fun matchesLocation(
    job: Job,
    location: String?,
  ): Boolean = location.isNullOrBlank() || contains(job.location, location.lowercase())

  private fun matchesWorkType(
    job: Job,
    workType: String?,
  ): Boolean = workType.isNullOrBlank() || job.workType.equals(workType, ignoreCase = true)

  private fun matchesSponsorship(
    job: Job,
    sponsorsH1b: Boolean?,
  ): Boolean = sponsorsH1b == null || job.sponsorsH1b == sponsorsH1b

  private fun matchesSource(
    job: Job,
    source: String?,
  ): Boolean = source.isNullOrBlank() || job.source.equals(source, ignoreCase = true)

  private fun contains(
    haystack: String?,
    needle: String,
  ): Boolean = haystack != null && haystack.lowercase().contains(needle)
}
