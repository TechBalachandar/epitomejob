package com.epitomejob.resume.service

import com.epitomejob.resume.model.Resume
import com.epitomejob.resume.repository.ResumeRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException
import java.util.Optional
import java.util.UUID

/**
 * ResumeService.downloadUrl: ownership is checked before a presigned URL
 * is minted, and a missing/foreign resume is a 404 (never a URL).
 */
@ExtendWith(MockitoExtension::class)
class ResumeDownloadTest {

  companion object {
    private val USER_ID: UUID = UUID.randomUUID()
    private val OTHER_ID: UUID = UUID.randomUUID()
  }

  @Mock
  private lateinit var resumes: ResumeRepository

  @Mock
  private lateinit var blob: BlobStorageService

  @AfterEach
  fun clearContext() {
    SecurityContextHolder.clearContext()
  }

  private fun authenticate() {
    SecurityContextHolder.getContext().authentication =
      UsernamePasswordAuthenticationToken(USER_ID.toString(), null, listOf())
  }

  private fun resume(owner: UUID): Resume {
    val r = Resume(owner, "$owner/abc.pdf", "abc.pdf", "pdf", 1234)
    r.id = UUID.randomUUID()
    return r
  }

  @Test
  fun downloadUrlMintsPresignedUrlForOwnResume() {
    authenticate()
    val mine = resume(USER_ID)
    `when`(resumes.findById(mine.id)).thenReturn(Optional.of(mine))
    `when`(blob.presignedGetUrl("${USER_ID}/abc.pdf"))
      .thenReturn("http://localhost:9000/resumes/${USER_ID}/abc.pdf?sig=x")

    val url = ResumeService(resumes, blob).downloadUrl(mine.id)

    assertEquals("http://localhost:9000/resumes/${USER_ID}/abc.pdf?sig=x", url)
    verify(blob).presignedGetUrl("${USER_ID}/abc.pdf")
  }

  @Test
  fun downloadUrlRejectsForeignResume() {
    authenticate()
    val foreign = resume(OTHER_ID)
    `when`(resumes.findById(foreign.id)).thenReturn(Optional.of(foreign))

    assertThrows(ResponseStatusException::class.java) {
      ResumeService(resumes, blob).downloadUrl(foreign.id)
    }
    // Both parameters need matchers: presignedGetUrl(path, expiryMinutes=15)
    // — a matcher for one arg and a raw value for the other is a
    // Mockito InvalidUseOfMatchersException.
    verify(blob, never()).presignedGetUrl(any(), any())
  }

  @Test
  fun downloadUrlRejectsMissingResume() {
    authenticate()
    val id = UUID.randomUUID()
    `when`(resumes.findById(id)).thenReturn(Optional.empty())

    assertThrows(ResponseStatusException::class.java) {
      ResumeService(resumes, blob).downloadUrl(id)
    }
  }
}
