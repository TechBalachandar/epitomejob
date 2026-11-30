package com.epitomejob.resumebuilder.service

import com.epitomejob.resumebuilder.common.constants.AppConstants
import com.epitomejob.resumebuilder.dto.ResumeBuilderDtos.ParseResponse
import com.fasterxml.jackson.databind.node.ObjectNode
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.ooxml.POIXMLException
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.apache.poi.xwpf.usermodel.XWPFTableRow
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.server.ResponseStatusException
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Extracts text from an uploaded resume and structures it.
 * PDF via PDFBox 3.0.2 — same approach as the monolith's ResumeService
 * (Loader.loadPDF + PDFTextStripper). DOCX via Apache POI XWPF, legacy DOC
 * via POI HWPF (WordExtractor). Best effort throughout: unparsed text is
 * always preserved in the state's rawText.
 */
@Service
class ResumeParseService(
  private val parser: ResumeStateParser,
) {
  fun parse(file: MultipartFile?): ParseResponse {
    val checked = validateFile(file)
    var text = extractText(checked)
    if (text.length > AppConstants.Parse.MAX_PARSED_TEXT_CHARS) {
      text = text.substring(0, AppConstants.Parse.MAX_PARSED_TEXT_CHARS)
    }
    val state: ObjectNode = parser.parse(text)
    return ParseResponse(state, text)
  }

  /** A present, non-empty file within the size limit, or a 400/413. Returns the file. */
  private fun validateFile(file: MultipartFile?): MultipartFile {
    if (file == null || file.isEmpty) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, AppConstants.Errors.NO_FILE_UPLOADED)
    }
    if (file.size > AppConstants.Parse.MAX_FILE_SIZE_BYTES) {
      throw ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, AppConstants.Errors.FILE_TOO_LARGE)
    }
    return file
  }

  /** Extracts the text by file extension; any extraction failure is a 400. */
  private fun extractText(file: MultipartFile): String {
    val name = file.originalFilename?.lowercase() ?: ""
    return try {
      val bytes = file.bytes
      when {
        name.endsWith(AppConstants.Parse.DOCX_EXTENSION) -> extractDocx(bytes)

        name.endsWith(AppConstants.Parse.DOC_EXTENSION) -> extractDoc(bytes)

        name.endsWith(AppConstants.Parse.PDF_EXTENSION) -> extractPdf(bytes)

        else -> throw ResponseStatusException(
          HttpStatus.BAD_REQUEST,
          AppConstants.Errors.UNSUPPORTED_FILE_TYPE,
        )
      }
    } catch (ex: IOException) {
      failParse(ex)
    } catch (ex: POIXMLException) {
      // Malformed Office XML inside an otherwise valid zip.
      failParse(ex)
    } catch (ex: IllegalArgumentException) {
      failParse(ex)
    }
  }

  /** Maps an extraction failure to the 400 the endpoint reports. */
  private fun failParse(e: Throwable): Nothing =
    throw ResponseStatusException(
      HttpStatus.BAD_REQUEST,
      AppConstants.Errors.PARSE_FAILED,
      e,
    )

  companion object {
    /** PDFBox 3: Loader.loadPDF (the 3.x API — PDDocument.load is gone). */
    @JvmStatic
    fun extractPdf(bytes: ByteArray): String {
      Loader.loadPDF(bytes).use { doc ->
        return PDFTextStripper().getText(doc)
      }
    }

    /** DOCX: paragraphs + table cells, in document order. */
    @JvmStatic
    fun extractDocx(bytes: ByteArray): String {
      val out = StringBuilder()
      ByteArrayInputStream(bytes).use { input ->
        XWPFDocument(input).use { doc ->
          for (paragraph in doc.paragraphs) {
            appendLine(out, paragraph.text)
          }
          for (table in doc.tables) {
            appendTable(out, table)
          }
        }
      }
      return out.toString()
    }

    private fun appendTable(
      out: StringBuilder,
      table: XWPFTable,
    ) {
      for (row in table.rows) {
        appendRow(out, row)
      }
    }

    private fun appendRow(
      out: StringBuilder,
      row: XWPFTableRow,
    ) {
      for (cell in row.tableCells) {
        appendLine(out, cell.text)
      }
    }

    /** Legacy .doc (OLE2): HWPF WordExtractor. */
    @JvmStatic
    fun extractDoc(bytes: ByteArray): String {
      ByteArrayInputStream(bytes).use { input ->
        HWPFDocument(input).use { doc ->
          WordExtractor(doc).use { extractor ->
            return extractor.text
          }
        }
      }
    }

    private fun appendLine(
      out: StringBuilder,
      line: String?,
    ) {
      if (line != null && line.isNotBlank()) {
        out.append(line.trim()).append('\n')
      }
    }
  }
}
