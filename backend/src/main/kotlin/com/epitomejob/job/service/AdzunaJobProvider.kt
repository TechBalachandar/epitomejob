package com.epitomejob.job.service

import com.epitomejob.common.constants.AppConstants
import com.epitomejob.job.model.Job
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Live Adzuna job provider. Calls the Adzuna Jobs API (US) and maps each
 * result to a [Job]. Bean only when
 * `epitomejob.jobs.provider=adzuna`.
 *
 * Requires the `ADZUNA_APP_ID` and `ADZUNA_APP_KEY` env vars;
 * on first use it throws [IllegalStateException] naming any that are
 * missing. The key is never logged: error messages never include the request
 * URL (which carries the credentials as query params).
 *
 * Adzuna pages are 1-based; Spring's [Pageable] is 0-based, so the
 * Adzuna page is `pageable.getPageNumber() + 1` and
 * `results_per_page` comes from the page size (capped at 50).
 * Adzuna's `what`/`where` handle the query/location server-side.
 * The `source` filter is honoured before any call (a non-Adzuna source
 * returns an empty page), and `sponsorsH1b=true` returns an empty page
 * because Adzuna cannot confirm H-1B sponsorship. `workType` is
 * filtered client-side on the fetched page: Adzuna reports contract type
 * (full/part-time, contract), not the app's Remote/Hybrid/Onsite
 * arrangement, so the returned total is Adzuna's unfiltered count when a
 * workType filter is applied.
 */
class AdzunaJobProvider : JobProvider {
  companion object {
    const val ENV_APP_ID = "ADZUNA_APP_ID"
    const val ENV_APP_KEY = "ADZUNA_APP_KEY"

    /** Source value on every Job this provider returns. Uppercase: Job
     * validates sources against `AppConstants.Job.SOURCES`, and the
     * source filter is case-insensitive, so `source=adzuna` matches. */
    @JvmField
    val SOURCE: String = AppConstants.Job.SOURCE_ADZUNA

    private const val BASE_URL = "https://api.adzuna.com/v1/api/jobs/us/search"
    private const val MAX_RESULTS_PER_PAGE = 50

    private fun defaultFetcher(): (String) -> String? {
      val client = RestClient.create()
      return { url ->
        client
          .get()
          .uri(url)
          .retrieve()
          .body(String::class.java)
      }
    }
  }

  private val env: (String) -> String?
  private val fetcher: (String) -> String?
  private val mapper: ObjectMapper

  constructor() : this(System::getenv, defaultFetcher(), ObjectMapper())

  /** Test seam: inject the env lookup, the HTTP fetcher (URL to response
   * body JSON), and the JSON mapper. */
  internal constructor(
    env: (String) -> String?,
    fetcher: (String) -> String?,
    mapper: ObjectMapper,
  ) {
    this.env = env
    this.fetcher = fetcher
    this.mapper = mapper
  }

  // The fetcher's exception is deliberately not chained: its message/URL may
  // carry the Adzuna app id/key as query params, and the cause would surface
  // it in logs. The rethrown error carries the HTTP status only.
  @Suppress("SwallowedException")
  override fun search(criteria: JobSearchCriteria): Page<Job> {
    // This provider only serves Adzuna jobs, and Adzuna cannot confirm
    // H-1B sponsorship — a different source or a sponsorship filter can
    // never match an Adzuna job.
    if (isOutOfScope(criteria)) {
      return Page.empty(criteria.pageable)
    }
    val missing = ArrayList<String>()
    if (isMissing(env(ENV_APP_ID))) {
      missing.add(ENV_APP_ID)
    }
    if (isMissing(env(ENV_APP_KEY))) {
      missing.add(ENV_APP_KEY)
    }
    if (missing.isNotEmpty()) {
      throw IllegalStateException(
        "Adzuna provider selected but missing env vars: ${missing.joinToString(", ")}" +
          " — set them to use epitomejob.jobs.provider=adzuna",
      )
    }
    val page = criteria.pageable.pageNumber + 1 // Adzuna pages are 1-based.
    val size = minOf(maxOf(criteria.pageable.pageSize, 1), MAX_RESULTS_PER_PAGE)
    val url = buildUrl(env(ENV_APP_ID)!!, env(ENV_APP_KEY)!!, criteria, page, size)
    // Never include the URL or the exception message: either may carry
    // the app id/key as query params. The HTTP status alone is safe.
    val body: String? =
      try {
        fetcher(url)
      } catch (e: RestClientResponseException) {
        error("Adzuna request failed (HTTP ${e.statusCode.value()})")
      } catch (e: RestClientException) {
        // Any other RestClient failure (I/O, unknown host): same treatment,
        // HTTP status unknown so the message carries no status.
        error("Adzuna request failed")
      }
    return parse(body, criteria.workType, criteria.pageable)
  }

  /**
   * True when this provider can never return a job for the criteria: a
   * source other than Adzuna, or a sponsorship filter Adzuna cannot satisfy.
   */
  private fun isOutOfScope(criteria: JobSearchCriteria): Boolean {
    val otherSource =
      !criteria.source.isNullOrBlank() && !SOURCE.equals(criteria.source, ignoreCase = true)
    return otherSource || criteria.sponsorsH1b == true
  }

  private fun buildUrl(
    appId: String,
    appKey: String,
    criteria: JobSearchCriteria,
    page: Int,
    size: Int,
  ): String {
    val url =
      StringBuilder(BASE_URL)
        .append('/')
        .append(page)
        .append("?app_id=")
        .append(encode(appId))
        .append("&app_key=")
        .append(encode(appKey))
        .append("&results_per_page=")
        .append(size)
    if (!criteria.query.isNullOrBlank()) {
      url.append("&what=").append(encode(criteria.query.trim()))
    }
    if (!criteria.location.isNullOrBlank()) {
      url.append("&where=").append(encode(criteria.location.trim()))
    }
    return url.toString()
  }

  private fun parse(
    body: String?,
    workType: String?,
    pageable: Pageable,
  ): Page<Job> {
    val root: JsonNode =
      try {
        mapper.readTree(body)
      } catch (e: JsonProcessingException) {
        throw IllegalStateException("Adzuna response could not be parsed", e)
      } catch (e: IllegalArgumentException) {
        // readTree(null): the fetcher returned no body at all.
        throw IllegalStateException("Adzuna response could not be parsed", e)
      }
    var total: Long = if (root.path("count").isNumber) root.path("count").asLong() else 0
    val jobs = ArrayList<Job>()
    for (item in root.path("results")) {
      jobs.add(toJob(item))
    }
    if (total == 0L) {
      total = jobs.size.toLong()
    }
    var filtered: List<Job> = jobs
    if (!workType.isNullOrBlank()) {
      filtered = jobs.filter { it.workType.equals(workType.trim(), ignoreCase = true) }
    }
    return PageImpl(filtered, pageable, total)
  }

  private fun toJob(item: JsonNode): Job {
    val title = item.path("title").asText("")
    val company = item.path("company").path("display_name").asText("")
    val location = item.path("location").path("display_name").asText("")
    val description = item.path("description").asText("")
    val workType = mapWorkType(item)
    val salaryMin = intOrNull(item, "salary_min")
    val salaryMax = intOrNull(item, "salary_max")
    var role = item.path("category").path("label").asText("")
    if (role.isBlank()) {
      role = AppConstants.Job.ROLE_GENERAL
    }
    val postedAt = parseCreated(item.path("created").asText(null))
    val job =
      Job(
        title,
        company,
        location,
        workType,
        salaryMin,
        salaryMax,
        false,
        listOf(),
        description,
        role,
        postedAt,
      )
    job.source = SOURCE
    val redirectUrl = item.path("redirect_url").asText(null)
    if (!redirectUrl.isNullOrBlank() &&
      (redirectUrl.startsWith("http://") || redirectUrl.startsWith("https://"))
    ) {
      job.sourceUrl = redirectUrl
    }
    return job
  }

  /**
   * Adzuna reports contract type/time (full_time, part_time, contract,
   * permanent), not the app's Remote/Hybrid/Onsite arrangement — that is
   * not in the Adzuna response, so the contract is the honest workType.
   */
  private fun mapWorkType(item: JsonNode): String {
    var raw = item.path("contract_type").asText("")
    if (raw.isBlank()) {
      raw = item.path("contract_time").asText("")
    }
    return when (raw.trim().lowercase()) {
      "part_time" -> "Part-time"
      "contract" -> "Contract"
      "permanent" -> "Permanent"
      else -> "Full-time"
    }
  }

  private fun intOrNull(
    item: JsonNode,
    field: String,
  ): Int? {
    val value = item.get(field)
    return if (value != null && value.isNumber) value.asInt() else null
  }

  private fun parseCreated(created: String?): Instant {
    if (created.isNullOrBlank()) {
      return Instant.now()
    }
    return try {
      Instant.parse(created.trim())
    } catch (e: DateTimeParseException) {
      // A malformed created date falls back to "now" (same as a missing one).
      Instant.now()
    }
  }

  private fun isMissing(value: String?): Boolean = value.isNullOrBlank()

  private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
}
