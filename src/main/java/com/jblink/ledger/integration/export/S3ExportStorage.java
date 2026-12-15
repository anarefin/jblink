package com.jblink.ledger.integration.export;

import com.jblink.ledger.service.ExportStorage;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;

/**
 * {@link ExportStorage} on MinIO/S3 (jledger 17, D-117.2): each object is a multipart upload whose
 * parts are cut every {@code partSize} bytes, so one running export holds one part in memory
 * whatever its size. The bucket is created on first use when it is missing. Objects are {@code
 * text/csv; charset=utf-8}.
 */
public class S3ExportStorage implements ExportStorage {

  private static final Logger log = LoggerFactory.getLogger(S3ExportStorage.class);
  static final String CONTENT_TYPE = "text/csv; charset=utf-8";

  private final S3Client s3;
  private final String bucket;
  private final int partSize;
  private volatile boolean bucketReady;

  public S3ExportStorage(S3Client s3, String bucket, int partSize) {
    this.s3 = s3;
    this.bucket = bucket;
    this.partSize = partSize;
  }

  @Override
  public String bucket() {
    return bucket;
  }

  @Override
  public Upload open(String key) {
    ensureBucket();
    String uploadId =
        s3.createMultipartUpload(
                CreateMultipartUploadRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(CONTENT_TYPE)
                    .build())
            .uploadId();
    return new MultipartUpload(key, uploadId);
  }

  private void ensureBucket() {
    if (bucketReady) {
      return;
    }
    synchronized (this) {
      if (bucketReady) {
        return;
      }
      try {
        s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
      } catch (NoSuchBucketException e) {
        try {
          s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
          log.info("export bucket {} created", bucket);
        } catch (BucketAlreadyOwnedByYouException raced) {
          // another node created it first
        }
      }
      bucketReady = true;
    }
  }

  private final class MultipartUpload implements Upload {

    private final String key;
    private final String uploadId;
    private final List<CompletedPart> parts = new ArrayList<>();
    private final byte[] buffer = new byte[partSize];
    private int filled;

    private final OutputStream out =
        new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            if (filled == buffer.length) {
              flushPart();
            }
            buffer[filled++] = (byte) b;
          }

          @Override
          public void write(byte[] bytes, int offset, int length) throws IOException {
            int off = offset;
            int left = length;
            while (left > 0) {
              if (filled == buffer.length) {
                flushPart();
              }
              int n = Math.min(left, buffer.length - filled);
              System.arraycopy(bytes, off, buffer, filled, n);
              filled += n;
              off += n;
              left -= n;
            }
          }
        };

    MultipartUpload(String key, String uploadId) {
      this.key = key;
      this.uploadId = uploadId;
    }

    @Override
    public OutputStream out() {
      return out;
    }

    private void flushPart() {
      int number = parts.size() + 1;
      String etag =
          s3.uploadPart(
                  UploadPartRequest.builder()
                      .bucket(bucket)
                      .key(key)
                      .uploadId(uploadId)
                      .partNumber(number)
                      .contentLength((long) filled)
                      .build(),
                  RequestBody.fromInputStream(
                      new java.io.ByteArrayInputStream(buffer, 0, filled), filled))
              .eTag();
      parts.add(CompletedPart.builder().partNumber(number).eTag(etag).build());
      filled = 0;
    }

    @Override
    public void complete() {
      if (filled > 0 || parts.isEmpty()) {
        flushPart();
      }
      s3.completeMultipartUpload(
          CompleteMultipartUploadRequest.builder()
              .bucket(bucket)
              .key(key)
              .uploadId(uploadId)
              .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build())
              .build());
    }

    @Override
    public void abort() {
      try {
        s3.abortMultipartUpload(
            AbortMultipartUploadRequest.builder()
                .bucket(bucket)
                .key(key)
                .uploadId(uploadId)
                .build());
      } catch (RuntimeException e) {
        log.warn("abort of export upload {} failed: {}", key, e.toString());
      }
    }
  }
}
