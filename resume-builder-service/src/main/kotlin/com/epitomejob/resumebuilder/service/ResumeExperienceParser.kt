package com.epitomejob.resumebuilder.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * The experience section: items start at a line carrying a date range
 * or a "Title at Company" / "Title | Company" header, with lines
 * starting with •, -, or * as bullets; a non-bullet continuation line
 * under a job is kept as a bullet so the text survives in the
 * structured state too.
 */
class ResumeExperienceParser(
  private val mapper: ObjectMapper,
) {
  companion object {
    /** A job header has at least this many words. */
    private const val HEADER_MIN_WORDS = 3

    /** A job header is at most this long. */
    private const val HEADER_MAX_LENGTH = 120
  }

  fun parseExperience(lines: List<String>): ArrayNode {
    val items = mapper.createArrayNode()
    val section = sectionLines(lines, Section.EXPERIENCE)
    var current: ObjectNode? = null
    for (rawLine in section) {
      val line = rawLine.trim()
      if (line.isEmpty()) {
        continue
      }
      current = handleLine(line, current, items)
    }
    return items
  }

  /** One line of the experience section; returns the current job item. */
  private fun handleLine(
    line: String,
    current: ObjectNode?,
    items: ArrayNode,
  ): ObjectNode? {
    val bullet = ResumeStateParser.BULLET.matcher(line)
    val next: ObjectNode?
    if (bullet.matches() && current != null) {
      (current.get("bullets") as ArrayNode).add(bullet.group(1).trim())
      next = current
    } else if (isJobHeader(line)) {
      next = newExperienceItem(line)
      items.add(next)
    } else {
      if (current != null) {
        // A non-bullet continuation line under a job: keep it as a bullet
        // so the text survives in the structured state too.
        (current.get("bullets") as ArrayNode).add(line)
      }
      next = current
    }
    return next
  }

  private fun isJobHeader(line: String): Boolean {
    if (ResumeStateParser.DATE_RANGE.matcher(line).find()) {
      return true
    }
    val lower = line.lowercase()
    return (lower.contains(" at ") || line.contains(" | ") || line.contains(" — ")) &&
      line.split("\\s+".toRegex()).size >= HEADER_MIN_WORDS && line.length <= HEADER_MAX_LENGTH
  }

  private fun newExperienceItem(header: String): ObjectNode {
    val item = mapper.createObjectNode()
    var title = header
    var company = ""
    var startDate = ""
    var endDate = ""
    val dates = ResumeStateParser.DATE_RANGE.matcher(header)
    if (dates.find()) {
      startDate = dates.group(1)
      endDate = dates.group(2)
      title =
        header
          .substring(0, dates.start())
          .trim()
          .replace("[,|\\-–—]+\$".toRegex(), "")
          .trim()
    }
    if (title.contains(" | ")) {
      val parts = splitTitleCompany(title, "\\s*\\|\\s*")
      title = parts[0]
      company = parts[1]
    } else if (title.lowercase().contains(" at ")) {
      val parts = title.split("(?i)\\s+at\\s+".toRegex(), limit = 2)
      title = parts[0].trim()
      company = parts[1].trim()
    } else if (title.contains(" — ")) {
      val parts = splitTitleCompany(title, "\\s+—\\s+")
      title = parts[0]
      company = parts[1]
    }
    item.put("title", title)
    item.put("company", company)
    item.put("startDate", startDate)
    item.put("endDate", endDate)
    item.set<JsonNode>("bullets", mapper.createArrayNode())
    return item
  }

  /**
   * Split a "A | B | ..." (or "A — B — ...") header into {title, company}.
   * The header may be title-first ("Junior Engineer | Difference Engine Co")
   * or company-first ("Zillion Technologies/Navy Federal | Lead Engineer").
   * Score the first two segments: swap when the first looks like a company
   * and the second looks like a title. Further segments (location, dates
   * the range regex missed) are dropped — the state has no field for them,
   * and lumping them into the company is what produced the swapped fields.
   * A location segment ("Remote", "Vienna, VA") is never a company.
   */
  private fun splitTitleCompany(
    head: String,
    separatorRegex: String,
  ): Array<String> {
    val parts = head.split(separatorRegex.toRegex())
    val first = parts[0].trim()
    val second = if (parts.size > 1) parts[1].trim() else ""
    val companyFirst =
      companyScore(first) > 0 &&
        titleScore(second) > titleScore(first) &&
        companyScore(first) >= companyScore(second)
    val titlePart = if (companyFirst) second else first
    var companyPart = if (companyFirst) first else second
    if (looksLikeLocation(companyPart)) {
      companyPart = ""
    }
    return arrayOf(titlePart, companyPart)
  }

  private fun companyScore(segment: String): Int {
    var score = 0
    for (word in segment.lowercase().split("[^a-z0-9]+".toRegex())) {
      if (ResumeStateParser.COMPANY_WORDS.contains(word)) {
        score++
      }
    }
    return score
  }

  private fun titleScore(segment: String): Int {
    var score = 0
    for (word in segment.lowercase().split("[^a-z0-9]+".toRegex())) {
      if (ResumeStateParser.TITLE_WORDS.contains(word)) {
        score++
      }
    }
    return score
  }

  private fun looksLikeLocation(segment: String): Boolean {
    val lower = segment.lowercase().trim()
    if (ResumeStateParser.LOCATION_WORDS.contains(lower)) {
      return true
    }
    // "City, ST" (e.g. "Vienna, VA") or "City, State".
    return lower.matches("[a-z .'-]+,\\s*[a-z]{2,}".toRegex())
  }
}
