package com.epitomejob.resumebuilder.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.stereotype.Service
import java.util.regex.Pattern

/**
 * Best-effort structured extraction from plain resume text. Anything that
 * cannot be structured is preserved verbatim in `rawText` — nothing
 * the user uploaded is ever silently dropped.
 *
 * Heuristics (line-based, deterministic — no LLM): the contact block is
 * read from the top lines ([ResumeContactParser]); sections are found by
 * heading lines (SUMMARY / EXPERIENCE / EDUCATION / SKILLS and common
 * variants); experience items start at a line carrying a date range or a
 * "Title at Company" / "Title | Company" header ([ResumeExperienceParser]),
 * with lines starting with •, -, or * as bullets; education lines split
 * on commas; skills split on commas, semicolons and bullets.
 */
@Service
class ResumeStateParser(
  private val mapper: ObjectMapper,
) {
  private val contactParser = ResumeContactParser(mapper)
  private val experienceParser = ResumeExperienceParser(mapper)

  /** Parses raw text into the resume-state JSON shape (see README §State). */
  fun parse(rawText: String?): ObjectNode {
    val text = rawText ?: ""
    val lines = text.lines().map { it.trim() }
    val state = mapper.createObjectNode()
    state.set<JsonNode>("contact", contactParser.parseContact(lines))
    state.put("summary", parseSectionText(lines, Section.SUMMARY))
    state.set<JsonNode>("experience", experienceParser.parseExperience(lines))
    state.set<JsonNode>("education", parseEducation(lines))
    state.set<JsonNode>("skills", parseSkills(lines))
    state.put("rawText", text)
    return state
  }

  /** An empty state for a blank document (POST /documents without state). */
  fun emptyState(): ObjectNode {
    val state = mapper.createObjectNode()
    val contact = mapper.createObjectNode()
    contact.put("fullName", "")
    contact.put("email", "")
    contact.put("phone", "")
    contact.put("linkedin", "")
    contact.put("location", "")
    state.set<JsonNode>("contact", contact)
    state.put("summary", "")
    state.set<JsonNode>("experience", mapper.createArrayNode())
    state.set<JsonNode>("education", mapper.createArrayNode())
    state.set<JsonNode>("skills", mapper.createArrayNode())
    state.put("rawText", "")
    return state
  }

  private fun parseSectionText(
    lines: List<String>,
    wanted: Section,
  ): String {
    val section = sectionLines(lines, wanted)
    return section.joinToString(" ").trim()
  }

  private fun parseEducation(lines: List<String>): ArrayNode {
    val items = mapper.createArrayNode()
    for (line in sectionLines(lines, Section.EDUCATION)) {
      if (line.isBlank()) {
        continue
      }
      val item = mapper.createObjectNode()
      val parts = line.split("\\s*,\\s*".toRegex())
      var year = ""
      val yearMatcher = ResumeStateParser.YEAR.matcher(line)
      if (yearMatcher.find()) {
        year = yearMatcher.group()
      }
      item.put("degree", if (parts.isNotEmpty()) parts[0].trim() else "")
      item.put("school", if (parts.size > 1) parts[1].trim() else "")
      item.put("year", year)
      items.add(item)
    }
    return items
  }

  private fun parseSkills(lines: List<String>): ArrayNode {
    val skills = LinkedHashSet<String>()
    for (line in sectionLines(lines, Section.SKILLS)) {
      val cleaned = ResumeStateParser.BULLET.matcher(line.trim()).replaceFirst("\$1")
      for (part in cleaned.split("[,;•·]".toRegex())) {
        val skill = part.trim()
        if (skill.isNotEmpty() && skill.length <= SKILL_MAX_LENGTH) {
          skills.add(skill)
        }
      }
    }
    val out = mapper.createArrayNode()
    skills.take(MAX_SKILLS).forEach { out.add(it) }
    return out
  }

  companion object {
    /** A skill token longer than this is noise, not a skill. */
    private const val SKILL_MAX_LENGTH = 60

    /** The state keeps at most this many skills. */
    private const val MAX_SKILLS = 100

    internal val EMAIL =
      Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    internal val PHONE =
      Pattern.compile("(\\+?1[\\s.\\-]?)?(\\(?\\d{3}\\)?[\\s.\\-]?)?\\d{3}[\\s.\\-]\\d{4}")
    internal val LINKEDIN =
      Pattern.compile("(linkedin\\.com/in/[^\\s,;]+)", Pattern.CASE_INSENSITIVE)
    internal val YEAR = Pattern.compile("\\b(19|20)\\d{2}\\b")
    internal val DATE_RANGE =
      Pattern.compile(
        "(?i)\\b((?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\\.?\\s+\\d{4}|\\d{4})\\s*(?:–|—|-|to)\\s*((?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\\.?\\s+\\d{4}|\\d{4}|Present|Current)\\b",
      )
    internal val BULLET = Pattern.compile("^\\s*[•\\-\\*·]\\s*(.*)$")

    /** Company-name signals: legal forms, org words, industry words. */
    internal val COMPANY_WORDS =
      setOf(
        "technologies",
        "technology",
        "tech",
        "inc",
        "llc",
        "ltd",
        "corp",
        "corporation",
        "federal",
        "credit",
        "union",
        "bank",
        "systems",
        "labs",
        "laboratories",
        "consulting",
        "group",
        "solutions",
        "services",
        "software",
        "company",
        "co",
        "industries",
        "partners",
        "global",
        "digital",
        "networks",
        "holdings",
        "enterprises",
        "associates",
        "international",
        "financial",
        "health",
        "communications",
        "media",
        "energy",
        "aerospace",
        "defense",
        "retail",
      )

    /** Role signals: words that appear in job titles. */
    internal val TITLE_WORDS =
      setOf(
        "engineer",
        "developer",
        "lead",
        "senior",
        "manager",
        "architect",
        "analyst",
        "consultant",
        "director",
        "designer",
        "tester",
        "scientist",
        "administrator",
        "specialist",
        "principal",
        "staff",
        "intern",
        "junior",
        "associate",
        "head",
        "owner",
        "founder",
        "president",
        "officer",
        "coordinator",
        "supervisor",
        "programmer",
        "devops",
        "sre",
        "qa",
        "product",
        "project",
        "scrum",
        "master",
      )

    /** Work-mode words: a segment that is a place/mode, not a title or a company. */
    internal val LOCATION_WORDS =
      setOf("remote", "hybrid", "onsite", "on-site", "on site")
  }
}

/** Lines belonging to a section (between its heading and the next heading). */
internal fun sectionLines(
  lines: List<String>,
  wanted: Section,
): List<String> {
  val out = ArrayList<String>()
  var inSection = false
  for (line in lines) {
    val heading = Section.headingOf(line)
    if (heading != null) {
      inSection = heading == wanted
      continue
    }
    if (inSection) {
      out.add(line)
    }
  }
  return out
}

internal enum class Section {
  SUMMARY,
  EXPERIENCE,
  EDUCATION,
  SKILLS,
  ;

  companion object {
    /** A heading line, or null. Matches "EXPERIENCE", "Experience:", "WORK HISTORY", ... */
    fun headingOf(line: String): Section? {
      var upper = line.trim().uppercase()
      if (upper.endsWith(":")) {
        upper = upper.substring(0, upper.length - 1)
      }
      return when (upper) {
        "SUMMARY", "PROFILE", "OBJECTIVE", "ABOUT",
        // Common heading variants: without these, "EXECUTIVE SUMMARY"
        // is read as the contact name (2 capitalised words) and the
        // preview header shows the heading instead of the person's name.
        "EXECUTIVE SUMMARY", "PROFESSIONAL SUMMARY", "CAREER SUMMARY",
        "PROFESSIONAL PROFILE", "CAREER PROFILE",
        "PROFESSIONAL OBJECTIVE", "CAREER OBJECTIVE",
        -> SUMMARY

        "EXPERIENCE", "WORK EXPERIENCE", "WORK HISTORY", "EMPLOYMENT",
        "PROFESSIONAL EXPERIENCE", "EMPLOYMENT HISTORY",
        -> EXPERIENCE

        "EDUCATION", "EDUCATION & CERTIFICATIONS", "EDUCATION AND CERTIFICATIONS" -> EDUCATION

        "SKILLS", "TECHNICAL SKILLS", "CORE SKILLS", "SKILLS & TECHNOLOGIES" -> SKILLS

        else -> null
      }
    }
  }
}
