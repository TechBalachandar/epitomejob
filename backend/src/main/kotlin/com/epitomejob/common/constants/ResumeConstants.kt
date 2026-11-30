package com.epitomejob.common.constants

/**
 * Resume storage (M4) constants.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Resume] re-exports them one-for-one
 * so every existing `AppConstants.Resume.*` reference keeps compiling
 * unchanged.
 */
object ResumeConstants {
  const val STATUS_UPLOADED = "UPLOADED"
  const val STATUS_READY = "READY"
  const val STATUS_FAILED = "FAILED"
  const val PDF_EXTENSION = ".pdf"
  const val PDF_CONTENT_TYPE = "application/pdf"
  const val DOC_EXTENSION = ".doc"
  const val DOC_CONTENT_TYPE = "application/msword"
  const val DOCX_EXTENSION = ".docx"
  const val DOCX_CONTENT_TYPE =
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
  const val MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024
  const val MAX_PARSED_TEXT_CHARS = 20_000

  /** Resume label (W6 contract §2b): optional, trimmed, 1–80 chars. */
  const val MAX_LABEL_LENGTH = 80
}
