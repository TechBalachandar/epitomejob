package com.epitomejob.resumebuilder.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * The contact block: read from the top non-empty lines, before the first
 * section heading. Email / phone / LinkedIn come from their patterns;
 * the name is the first proper-noun line of 2–5 capitalised words; the
 * location is the first "City, ST"-style line.
 */
class ResumeContactParser(
  private val mapper: ObjectMapper,
) {
  companion object {
    /** Non-empty lines scanned before giving up on the contact block. */
    private const val CONTACT_SCAN_MAX_LINES = 8

    /** A name has at least this many words... */
    private const val NAME_MIN_WORDS = 2

    /** ...and at most this many. */
    private const val NAME_MAX_WORDS = 5

    /** A "City, ST" line is at most this long. */
    private const val LOCATION_MAX_LENGTH = 40
  }

  fun parseContact(lines: List<String>): ObjectNode {
    val draft = ContactDraft()
    for (line in contactLines(lines)) {
      val emailMatcher = ResumeStateParser.EMAIL.matcher(line)
      if (draft.email.isEmpty() && emailMatcher.find()) {
        draft.email = emailMatcher.group()
      }
      val phoneMatcher = ResumeStateParser.PHONE.matcher(line)
      if (draft.phone.isEmpty() && phoneMatcher.find()) {
        draft.phone = phoneMatcher.group().trim()
      }
      val linkedinMatcher = ResumeStateParser.LINKEDIN.matcher(line)
      if (draft.linkedin.isEmpty() && linkedinMatcher.find()) {
        draft.linkedin = linkedinMatcher.group(1)
      }
      // A name may sit on a "Name | Title | Location" line: only the first
      // segment (before the first "|") is a name candidate. Without this,
      // a name on such a line is skipped and a later heading ("EXECUTIVE
      // SUMMARY" — 2 capitalised words) is misread as the name.
      val nameCandidate = nameCandidateOf(line)
      if (draft.name.isEmpty() && isNameCandidate(nameCandidate)) {
        draft.name = nameCandidate
      }
      if (draft.location.isEmpty() && isLocationLine(line, draft.name)) {
        draft.location = line
      }
    }
    val contact = mapper.createObjectNode()
    contact.put("fullName", draft.name)
    contact.put("email", draft.email)
    contact.put("phone", draft.phone)
    contact.put("linkedin", draft.linkedin)
    contact.put("location", draft.location)
    return contact
  }

  /**
   * The contact lines: non-empty lines from the top, stopping at the
   * first section heading or after [CONTACT_SCAN_MAX_LINES] lines.
   */
  private fun contactLines(lines: List<String>): List<String> =
    lines
      .filter { it.isNotEmpty() }
      .withIndex()
      .takeWhile { (index, line) ->
        index < CONTACT_SCAN_MAX_LINES && Section.headingOf(line) == null
      }.map { it.value }

  private fun nameCandidateOf(line: String): String =
    if (line.contains("|")) {
      line.substring(0, line.indexOf('|')).trim()
    } else {
      line
    }

  /**
   * A name is a proper noun: 2–5 words, every word capitalised, with no
   * email, "@", "linkedin" or digit. Without the capitalisation check,
   * any 2-5 word lowercase line ("just some words") is misread as the
   * contact name and unstructured text looks structured.
   */
  private fun isNameCandidate(candidate: String): Boolean {
    val words = candidate.split("\\s+".toRegex())
    val noContactInfo =
      !ResumeStateParser.EMAIL.matcher(candidate).find() &&
        !candidate.contains("@") &&
        !candidate.lowercase().contains("linkedin") &&
        candidate.none { it.isDigit() }
    val properNoun =
      words.size in NAME_MIN_WORDS..NAME_MAX_WORDS &&
        words.all { it.isNotEmpty() && it[0].isUpperCase() }
    return noContactInfo && properNoun
  }

  /** "City, ST": one comma, no email/year, not the name line itself. */
  private fun isLocationLine(
    line: String,
    name: String,
  ): Boolean {
    val shape =
      line.contains(",") && line.split(",").size == 2 && line.length <= LOCATION_MAX_LENGTH
    val notOtherField =
      !line.contains("@") && !ResumeStateParser.YEAR.matcher(line).find() && name != line
    return shape && notOtherField
  }

  private class ContactDraft {
    var name = ""
    var email = ""
    var phone = ""
    var linkedin = ""
    var location = ""
  }
}
