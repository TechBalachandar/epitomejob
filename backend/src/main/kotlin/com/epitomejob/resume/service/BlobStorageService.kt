package com.epitomejob.resume.service

import io.minio.BucketExistsArgs
import io.minio.GetPresignedObjectUrlArgs
import io.minio.MakeBucketArgs
import io.minio.MinioClient
import io.minio.PutObjectArgs
import io.minio.http.Method
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Object storage behind a plain S3 API (RustFS locally, S3-compatible
 * anywhere). The MinIO Java SDK is used purely as an S3 client — no
 * MinIO-specific server feature is required.
 */
@Service
class BlobStorageService internal constructor(
  private val minio: MinioClient,
  private val bucket: String,
  // A second client for presigning, pointed at the BROWSER-reachable
  // endpoint. Defaults to [minio]: in tests and in any deployment where
  // the storage endpoint is already browser-reachable, the two are the
  // same client. In compose the internal endpoint is http://rustfs:9000
  // (a Docker-network name the browser cannot resolve), so the public
  // endpoint is http://localhost:9000 — see MINIO_PUBLIC_ENDPOINT.
  private val presignMinio: MinioClient = minio,
) {
  /**
   * @Autowired is required here: this class has two constructors, and with
   * more than one Spring picks none of them implicitly — without it the
   * app fails to boot with "No default constructor found".
   */
  @Autowired
  constructor(
    @Value("\${app.minio.endpoint}") endpoint: String,
    @Value("\${app.minio.access-key}") accessKey: String,
    @Value("\${app.minio.secret-key}") secretKey: String,
    @Value("\${app.minio.bucket}") bucket: String,
    @Value("\${app.minio.public-endpoint:\${app.minio.endpoint}}") publicEndpoint: String,
  ) : this(
    MinioClient
      .builder()
      .endpoint(endpoint)
      .credentials(accessKey, secretKey)
      .build(),
    bucket,
    MinioClient
      .builder()
      .endpoint(publicEndpoint)
      .credentials(accessKey, secretKey)
      .build(),
  )

  fun put(
    path: String,
    data: InputStream,
    size: Long,
    contentType: String,
  ) {
    if (!minio.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
      minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build())
    }
    minio.putObject(
      PutObjectArgs
        .builder()
        .bucket(bucket)
        .`object`(path)
        .stream(data, size, -1)
        .contentType(contentType)
        .build(),
    )
  }

  /**
   * A time-limited direct-download URL for a stored object (System Design
   * p.2). The backend never streams file bytes: the browser fetches the
   * object straight from storage, so a large resume download cannot hold
   * a backend thread or blow up backend memory. 15 minutes is enough to
   * click through and start the download, and short enough that a leaked
   * link stops working on its own. The URL is unguessable (SigV4-signed)
   * but anyone holding it can download the file until it expires — the
   * endpoint that mints it must still check ownership first
   * (ResumeService.downloadUrl).
   */
  fun presignedGetUrl(
    path: String,
    expiryMinutes: Long = DEFAULT_PRESIGN_MINUTES,
  ): String =
    presignMinio.getPresignedObjectUrl(
      GetPresignedObjectUrlArgs
        .builder()
        .method(Method.GET)
        .bucket(bucket)
        .`object`(path)
        .expiry(expiryMinutes.toInt(), TimeUnit.MINUTES)
        .build(),
    )

  companion object {
    const val DEFAULT_PRESIGN_MINUTES = 15L
  }
}
