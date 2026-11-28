package com.jblink.ledger.integration.backup;

import com.jblink.ledger.integration.backup.PgDump.BackupFailure;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Streams a dump into one S3 multipart upload, a part at a time: at most one part ({@code
 * ledger.backup.s3.part-size}) of the dump is in memory, whatever its total size. Any failure,
 * including the producer failing after the last byte, aborts the upload so no partial object or
 * orphaned parts remain.
 */
final class S3StreamUploader implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(S3StreamUploader.class);

  private final S3Client s3;
  private final String bucket;
  private final int partSize;
  private final boolean createBucket;

  S3StreamUploader(S3Client s3, String bucket, int partSize, boolean createBucket) {
    this.s3 = s3;
    this.bucket = bucket;
    this.partSize = partSize;
    this.createBucket = createBucket;
  }

  /**
   * Uploads {@code in} to {@code key}. {@code beforeComplete} runs once the stream is exhausted and
   * may throw to abort the upload (the dump's exit status is checked there).
   *
   * @throws BackupFailure when anything fails; the upload has then been aborted
   */
  void upload(String key, InputStream in, Runnable beforeComplete) {
    if (createBucket) {
      ensureBucket();
    }
    String uploadId;
    try {
      uploadId = s3.createMultipartUpload(r -> r.bucket(bucket).key(key)).uploadId();
    } catch (SdkException e) {
      throw new BackupFailure("S3 multipart upload could not start: " + e.getMessage(), e);
    }
    try {
      List<CompletedPart> parts = uploadParts(key, uploadId, in);
      beforeComplete.run();
      s3.completeMultipartUpload(
          r -> r.bucket(bucket).key(key).uploadId(uploadId).multipartUpload(m -> m.parts(parts)));
    } catch (RuntimeException e) {
      abort(key, uploadId, e);
      throw e instanceof BackupFailure f
          ? f
          : new BackupFailure("S3 upload failed: " + e.getMessage(), e);
    }
  }

  @Override
  public void close() {
    s3.close();
  }

  private List<CompletedPart> uploadParts(String key, String uploadId, InputStream in) {
    List<CompletedPart> parts = new ArrayList<>();
    byte[] buffer = new byte[partSize];
    int partNumber = 1;
    while (true) {
      int n = fill(in, buffer);
      if (n == 0 && !parts.isEmpty()) {
        return parts;
      }
      int number = partNumber++;
      String etag =
          s3.uploadPart(
                  r -> r.bucket(bucket).key(key).uploadId(uploadId).partNumber(number),
                  RequestBody.fromBytes(n == buffer.length ? buffer : copy(buffer, n)))
              .eTag();
      parts.add(CompletedPart.builder().partNumber(number).eTag(etag).build());
      if (n < buffer.length) {
        return parts;
      }
    }
  }

  private static int fill(InputStream in, byte[] buffer) {
    try {
      return in.readNBytes(buffer, 0, buffer.length);
    } catch (IOException e) {
      throw BackupFailure.of("reading the pg_dump output failed", e);
    }
  }

  private static byte[] copy(byte[] buffer, int n) {
    byte[] part = new byte[n];
    System.arraycopy(buffer, 0, part, 0, n);
    return part;
  }

  private void abort(String key, String uploadId, @Nullable Throwable cause) {
    try {
      s3.abortMultipartUpload(r -> r.bucket(bucket).key(key).uploadId(uploadId));
    } catch (SdkException e) {
      log.warn("aborting S3 multipart upload of {} failed: {}", key, e.getMessage());
      if (cause != null) {
        cause.addSuppressed(e);
      }
    }
  }

  private void ensureBucket() {
    try {
      s3.headBucket(r -> r.bucket(bucket));
    } catch (NoSuchBucketException e) {
      create();
    } catch (S3Exception e) {
      if (e.statusCode() != 404) {
        throw new BackupFailure("S3 bucket check failed: " + e.getMessage(), e);
      }
      create();
    } catch (SdkException e) {
      throw new BackupFailure("S3 bucket check failed: " + e.getMessage(), e);
    }
  }

  private void create() {
    try {
      s3.createBucket(r -> r.bucket(bucket));
      log.info("created backup bucket {}", bucket);
    } catch (SdkException e) {
      throw new BackupFailure("S3 bucket could not be created: " + e.getMessage(), e);
    }
  }
}
