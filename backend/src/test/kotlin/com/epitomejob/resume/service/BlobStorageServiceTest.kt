package com.epitomejob.resume.service

import io.minio.BucketExistsArgs
import io.minio.GetPresignedObjectUrlArgs
import io.minio.MakeBucketArgs
import io.minio.MinioClient
import io.minio.PutObjectArgs
import io.minio.http.Method
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.junit.jupiter.MockitoExtension
import java.io.ByteArrayInputStream

@ExtendWith(MockitoExtension::class)
class BlobStorageServiceTest {
  @Mock
  private lateinit var minio: MinioClient

  @Test
  fun putCreatesBucketWhenMissing() {
    Mockito.`when`(minio.bucketExists(any(BucketExistsArgs::class.java))).thenReturn(false)

    BlobStorageService(minio, "resumes")
      .put("u1/file.pdf", ByteArrayInputStream("x".toByteArray()), 1, "application/pdf")

    verify(minio).makeBucket(any(MakeBucketArgs::class.java))
    verify(minio).putObject(any(PutObjectArgs::class.java))
  }

  @Test
  fun putSkipsBucketCreationWhenBucketExists() {
    Mockito.`when`(minio.bucketExists(any(BucketExistsArgs::class.java))).thenReturn(true)

    BlobStorageService(minio, "resumes")
      .put("u1/file.pdf", ByteArrayInputStream("x".toByteArray()), 1, "application/pdf")

    verify(minio, never()).makeBucket(any(MakeBucketArgs::class.java))
    verify(minio).putObject(any(PutObjectArgs::class.java))
  }

  @Test
  fun presignedGetUrlMintsGetUrlWithFifteenMinuteExpiry() {
    val url = "http://localhost:9000/resumes/u1/abc.pdf?X-Amz-Algorithm=AWS4-HMAC-SHA256"
    Mockito
      .`when`(minio.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs::class.java)))
      .thenReturn(url)

    val result = BlobStorageService(minio, "resumes").presignedGetUrl("u1/abc.pdf")

    assertEquals(url, result)
    val captor = ArgumentCaptor.forClass(GetPresignedObjectUrlArgs::class.java)
    verify(minio).getPresignedObjectUrl(captor.capture())
    val args = captor.value
    assertEquals("resumes", args.bucket())
    assertEquals("u1/abc.pdf", args.`object`())
    assertEquals(Method.GET, args.method())
    assertEquals(900, args.expiry(), "15 minutes in seconds")
  }

  @Test
  fun presignedGetUrlUsesThePresignClientNotTheInternalOne() {
    // The internal client points at http://rustfs:9000 (unreachable from
    // a browser); presigning must use the public-endpoint client.
    val presign = Mockito.mock(MinioClient::class.java)
    val url = "http://localhost:9000/resumes/u1/abc.pdf?X-Amz-Signature=x"
    Mockito
      .`when`(presign.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs::class.java)))
      .thenReturn(url)

    val result = BlobStorageService(minio, "resumes", presign).presignedGetUrl("u1/abc.pdf")

    assertEquals(url, result)
    verify(presign).getPresignedObjectUrl(any(GetPresignedObjectUrlArgs::class.java))
    verify(minio, never()).getPresignedObjectUrl(any(GetPresignedObjectUrlArgs::class.java))
  }
}
