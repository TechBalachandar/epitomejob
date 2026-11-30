package com.epitomejob.resumebuilder.service

import com.epitomejob.resumebuilder.common.constants.AppConstants
import com.fasterxml.jackson.databind.JsonNode
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Joins the non-blank parts with a separator (trimming each part).
 * Shared by the DOCX builder and the PDF renderer.
 */
internal fun joinNonEmpty(
  separator: String,
  vararg parts: String,
): String {
  val out = StringBuilder()
  for (part in parts) {
    if (part.isNotBlank()) {
      if (out.isNotEmpty()) {
        out.append(separator)
      }
      out.append(part.trim())
    }
  }
  return out.toString()
}

/**
 * File export from a document's state.
 * PDF: rendered natively with PDFBox 3 (no HTML engine). OpenHTMLToPDF 1.0.10
 * was compiled against PDFBox 2 and throws NoSuchFieldError on PDFBox 3
 * (PDType1Font.COURIER_BOLD_OBLIQUE was removed in 3.x), so the HTML
 * template is not used for PDF — the content is drawn section by section,
 * mirroring exportDocx, and the templateId only validates the template
 * exists (same section order for every template).
 * DOCX: Apache POI XWPF builds the document from the state, section by section.
 */
@Service
class ExportService(
  private val templates: TemplateService,
) {
  companion object {
    /** Full name heading in DOCX. */
    private const val NAME_FONT_SIZE = 20

    /** Section headings ("Summary", "Experience", ...) in DOCX. */
    private const val SECTION_FONT_SIZE = 14

    /** Job title lines in DOCX. */
    private const val JOB_TITLE_FONT_SIZE = 12
  }

  fun exportPdf(
    templateId: String,
    state: JsonNode,
  ): ByteArray {
    // Validates the template exists (404 for an unknown id), same as before.
    templates.getTemplate(templateId)
    try {
      PDDocument().use { doc ->
        val renderer = PdfRenderer(doc)
        renderer.render(state)
        ByteArrayOutputStream().use { out ->
          doc.save(out)
          return out.toByteArray()
        }
      }
    } catch (ex: IOException) {
      throw ResponseStatusException(
        HttpStatus.INTERNAL_SERVER_ERROR,
        AppConstants.Errors.EXPORT_FAILED,
        ex,
      )
    }
  }

  @Suppress("UnusedParameter") // templateId is accepted for API symmetry; see the note in the body.
  fun exportDocx(
    templateId: String,
    state: JsonNode,
  ): ByteArray {
    // templateId is accepted for API symmetry (the DOCX layout follows the
    // same section order as every template); the content comes from state.
    try {
      XWPFDocument().use { doc ->
        ByteArrayOutputStream().use { out ->
          addContact(doc, state.path("contact"))
          addSummary(doc, state)
          addExperience(doc, state.path("experience"))
          addEducation(doc, state.path("education"))
          addSkills(doc, state.path("skills"))
          doc.write(out)
          return out.toByteArray()
        }
      }
    } catch (ex: IOException) {
      throw ResponseStatusException(
        HttpStatus.INTERNAL_SERVER_ERROR,
        AppConstants.Errors.EXPORT_FAILED,
        ex,
      )
    }
  }

  private fun addContact(
    doc: XWPFDocument,
    contact: JsonNode,
  ) {
    addHeading(doc, contact.path("fullName").asText(""), NAME_FONT_SIZE, true)
    addLine(
      doc,
      joinNonEmpty(
        " | ",
        contact.path("email").asText(""),
        contact.path("phone").asText(""),
        contact.path("linkedin").asText(""),
        contact.path("location").asText(""),
      ),
      false,
    )
  }

  private fun addSummary(
    doc: XWPFDocument,
    state: JsonNode,
  ) {
    val summary = state.path("summary").asText("")
    if (summary.isNotBlank()) {
      addHeading(doc, "Summary", SECTION_FONT_SIZE, true)
      // The summary slot also carries cover letters, which are
      // multi-paragraph text: blank-line-separated blocks become
      // separate paragraphs, single newlines inside a block become
      // line breaks via addLine.
      val blocks =
        summary
          .replace("\r\n", "\n")
          .replace("\r", "\n")
          .split(Regex("\\n\\s*\\n"))
      for (block in blocks) {
        if (block.isBlank()) continue
        addLine(doc, block.trim(), false)
      }
    }
  }

  private fun addExperience(
    doc: XWPFDocument,
    experience: JsonNode,
  ) {
    if (!experience.isArray || experience.isEmpty) {
      return
    }
    addHeading(doc, "Experience", SECTION_FONT_SIZE, true)
    for (job in experience) {
      addJob(doc, job)
    }
  }

  private fun addJob(
    doc: XWPFDocument,
    job: JsonNode,
  ) {
    addHeading(
      doc,
      job.path("title").asText("") + " — " +
        job.path("company").asText(""),
      JOB_TITLE_FONT_SIZE,
      true,
    )
    addLine(
      doc,
      joinNonEmpty(
        " – ",
        job.path("startDate").asText(""),
        job.path("endDate").asText(""),
      ),
      false,
    )
    val bullets = job.path("bullets")
    if (bullets.isArray) {
      for (bullet in bullets) {
        addLine(doc, "• " + bullet.asText(""), false)
      }
    }
  }

  private fun addEducation(
    doc: XWPFDocument,
    education: JsonNode,
  ) {
    if (!education.isArray || education.isEmpty) {
      return
    }
    addHeading(doc, "Education", SECTION_FONT_SIZE, true)
    for (item in education) {
      addLine(
        doc,
        joinNonEmpty(
          ", ",
          item.path("degree").asText(""),
          item.path("school").asText(""),
          item.path("year").asText(""),
        ),
        false,
      )
    }
  }

  private fun addSkills(
    doc: XWPFDocument,
    skills: JsonNode,
  ) {
    if (!skills.isArray || skills.isEmpty) {
      return
    }
    addHeading(doc, "Skills", SECTION_FONT_SIZE, true)
    val joined = StringBuilder()
    for (skill in skills) {
      if (joined.isNotEmpty()) {
        joined.append(", ")
      }
      joined.append(skill.asText(""))
    }
    addLine(doc, joined.toString(), false)
  }

  private fun addHeading(
    doc: XWPFDocument,
    text: String,
    fontSize: Int,
    bold: Boolean,
  ) {
    val paragraph = doc.createParagraph()
    val run = paragraph.createRun()
    run.setText(text)
    run.setFontSize(fontSize)
    run.setBold(bold)
  }

  private fun addLine(
    doc: XWPFDocument,
    text: String,
    bold: Boolean,
  ) {
    val paragraph = doc.createParagraph()
    // A literal "\n" inside a run is not a line break in Word (it
    // needs a <w:br/>), so split the text into lines and join them
    // with breaks — one run per line, so setText is only ever called
    // once per run.
    val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    for ((index, line) in lines.withIndex()) {
      val run = paragraph.createRun()
      if (index > 0) {
        run.addBreak()
      }
      if (line.isNotEmpty()) {
        run.setText(line)
      }
      run.setBold(bold)
    }
  }

  /**
   * Draws the resume state as PDF text, section by section (same order as
   * exportDocx). ASCII separators only — the standard-14 Helvetica font
   * has no em-dash / bullet glyphs in WinAnsiEncoding.
   */
  private class PdfRenderer(
    private val doc: PDDocument,
  ) {
    companion object {
      /** Page margin on all sides (points). */
      private const val MARGIN = 50f

      /** Y of the first line on a fresh page (points from the bottom). */
      private const val PAGE_TOP_Y = 780f

      /** Full name heading. */
      private const val NAME_FONT_SIZE = 20f

      /** Line advance after the full name heading. */
      private const val NAME_LEADING = 26f

      /** Body text size. */
      private const val BODY_FONT_SIZE = 11f

      /** Line advance for body text. */
      private const val BODY_LEADING = 15f

      /** Section headings ("Summary", "Experience", ...). */
      private const val SECTION_FONT_SIZE = 14f

      /** Line advance after a section heading. */
      private const val SECTION_LEADING = 19f

      /** Job title lines. */
      private const val JOB_TITLE_FONT_SIZE = 12f

      /** Line advance after a job title. */
      private const val JOB_TITLE_LEADING = 16f

      /** Gap after the contact line. */
      private const val CONTACT_GAP = 4f

      /** Gap after a section. */
      private const val SECTION_GAP = 8f

      /** PDFBox string widths are in 1/1000 em units. */
      private const val FONT_WIDTH_SCALE = 1000f
    }

    private val bold = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
    private val plain = PDType1Font(Standard14Fonts.FontName.HELVETICA)
    private val pageWidth = PDRectangle.A4.width
    private val textWidth = pageWidth - 2 * MARGIN
    private var page = PDPage(PDRectangle.A4)
    private var content = PDPageContentStream(doc, page)
    private var y = PAGE_TOP_Y

    init {
      doc.addPage(page)
    }

    fun render(state: JsonNode) {
      renderContact(state.path("contact"))
      renderSummary(state)
      renderExperience(state.path("experience"))
      renderEducation(state.path("education"))
      renderSkills(state.path("skills"))
      content.close()
    }

    private fun renderContact(contact: JsonNode) {
      heading(contact.path("fullName").asText(""), NAME_FONT_SIZE, NAME_LEADING)
      y -= CONTACT_GAP
      line(
        joinNonEmpty(
          " | ",
          contact.path("email").asText(""),
          contact.path("phone").asText(""),
          contact.path("linkedin").asText(""),
          contact.path("location").asText(""),
        ),
        plain,
        BODY_FONT_SIZE,
        BODY_LEADING,
      )
      y -= SECTION_GAP
    }

    private fun renderSummary(state: JsonNode) {
      val summary = state.path("summary").asText("")
      if (summary.isNotBlank()) {
        heading("Summary", SECTION_FONT_SIZE, SECTION_LEADING)
        line(summary, plain, BODY_FONT_SIZE, BODY_LEADING)
        y -= SECTION_GAP
      }
    }

    private fun renderExperience(experience: JsonNode) {
      if (!experience.isArray || experience.isEmpty) {
        return
      }
      heading("Experience", SECTION_FONT_SIZE, SECTION_LEADING)
      for (job in experience) {
        renderJob(job)
      }
      y -= SECTION_GAP
    }

    private fun renderJob(job: JsonNode) {
      heading(
        job.path("title").asText("") + " - " +
          job.path("company").asText(""),
        JOB_TITLE_FONT_SIZE,
        JOB_TITLE_LEADING,
      )
      line(
        joinNonEmpty(
          " - ",
          job.path("startDate").asText(""),
          job.path("endDate").asText(""),
        ),
        plain,
        BODY_FONT_SIZE,
        BODY_LEADING,
      )
      val bullets = job.path("bullets")
      if (bullets.isArray) {
        for (bullet in bullets) {
          line("- " + bullet.asText(""), plain, BODY_FONT_SIZE, BODY_LEADING)
        }
      }
    }

    private fun renderEducation(education: JsonNode) {
      if (!education.isArray || education.isEmpty) {
        return
      }
      heading("Education", SECTION_FONT_SIZE, SECTION_LEADING)
      for (item in education) {
        line(
          joinNonEmpty(
            ", ",
            item.path("degree").asText(""),
            item.path("school").asText(""),
            item.path("year").asText(""),
          ),
          plain,
          BODY_FONT_SIZE,
          BODY_LEADING,
        )
      }
      y -= SECTION_GAP
    }

    private fun renderSkills(skills: JsonNode) {
      if (!skills.isArray || skills.isEmpty) {
        return
      }
      heading("Skills", SECTION_FONT_SIZE, SECTION_LEADING)
      val joined = StringBuilder()
      for (skill in skills) {
        if (joined.isNotEmpty()) {
          joined.append(", ")
        }
        joined.append(skill.asText(""))
      }
      line(joined.toString(), plain, BODY_FONT_SIZE, BODY_LEADING)
    }

    private fun heading(
      text: String,
      size: Float,
      leading: Float,
    ) {
      if (text.isNotBlank()) {
        line(text, bold, size, leading)
      }
    }

    private fun line(
      text: String,
      font: PDType1Font,
      size: Float,
      leading: Float,
    ) {
      if (text.isBlank()) {
        return
      }
      for (wrapped in wrap(text, font, size)) {
        if (y - leading < MARGIN) {
          // Out of room: close this page and start a fresh one.
          content.close()
          page = PDPage(PDRectangle.A4)
          doc.addPage(page)
          content = PDPageContentStream(doc, page)
          y = PAGE_TOP_Y
        }
        if (wrapped.isEmpty()) {
          // Blank line from a paragraph break — advance, draw nothing.
          y -= leading
          continue
        }
        content.beginText()
        content.setFont(font, size)
        content.newLineAtOffset(MARGIN, y)
        content.showText(wrapped)
        content.endText()
        y -= leading
      }
    }

    private fun wrap(
      text: String,
      font: PDType1Font,
      size: Float,
    ): List<String> {
      val lines = mutableListOf<String>()
      // Split on newlines first: wrap used to split only on spaces, so
      // a "\n" stayed embedded in a word token and showText was fed a
      // control character WinAnsi Helvetica has no glyph for (missing
      // glyph at best, a thrown exception and a failed export at
      // worst). Blank segments become blank lines, so paragraph breaks
      // survive. Other C0 control characters are stripped for the same
      // reason; "\r" is normalised to "\n" before splitting.
      val clean =
        text
          .replace("\r\n", "\n")
          .replace("\r", "\n")
          .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
      for (segment in clean.split("\n")) {
        if (segment.isBlank()) {
          lines.add("")
          continue
        }
        var current = StringBuilder()
        for (word in segment.split(" ")) {
          val trial = if (current.isEmpty()) word else "$current $word"
          val width = font.getStringWidth(trial) / FONT_WIDTH_SCALE * size
          if (width > textWidth && current.isNotEmpty()) {
            lines.add(current.toString())
            current = StringBuilder(word)
          } else {
            current = StringBuilder(trial)
          }
        }
        if (current.isNotEmpty()) {
          lines.add(current.toString())
        }
      }
      return lines
    }
  }
}
