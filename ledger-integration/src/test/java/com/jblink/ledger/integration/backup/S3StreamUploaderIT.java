package com.jblink.ledger.integration.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.testsupport.MinioTestContainer;
import java.io.ByteArrayInputStream;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * The multipart streaming behind {@code GET /backup-s3} against MinIO (08 §9): a dump larger than a
 * part arrives intact in several parts, a missing bucket is created when asked, and a failure after
 * the last part aborts the upload.
 */
class S3StreamUploaderIT {

  static final int PART = (int) DataSize.ofMegabytes(5).toBytes();
  static S3Client s3;

  @BeforeAll
  static void client() {
    s3 =
        BackupConfiguration.client(
            new BackupProperties.S3(
                MinioTestContainer.endpoint(),
                "unused",
                MinioTestContainer.REGION,
                true,
                MinioTestContainer.ACCESS_KEY,
                MinioTestContainer.SECRET_KEY,
                "",
                DataSize.ofMegabytes(5),
                false));
  }

  @AfterAll
  static void close() {
    s3.close();
  }

  @Test
  void aDumpLargerThanAPartArrivesIntactInAFreshlyCreatedBucket() {
    String bucket = "created-" + UUID.randomUUID();
    byte[] dump = new byte[2 * PART + 12_345];
    new Random(39).nextBytes(dump);
    int[] completions = {0};

    new S3StreamUploader(s3, bucket, PART, true)
        .upload("day/ledger.sql", new ByteArrayInputStream(dump), () -> completions[0]++);

    assertThat(completions[0]).isEqualTo(1);
    assertThat(s3.getObjectAsBytes(r -> r.bucket(bucket).key("day/ledger.sql")).asByteArray())
        .isEqualTo(dump);
  }

  @Test
  void aFailureBeforeCompletionAbortsTheUpload() {
    String bucket = "aborted-" + UUID.randomUUID();
    s3.createBucket(r -> r.bucket(bucket));
    byte[] dump = new byte[PART + 1];

    assertThatThrownBy(() ->
            new S3StreamUploader(s3, bucket, PART, false)
                .upload(
                    "ledger.sql",
                    new ByteArrayInputStream(dump),
                    () -> {
                      throw new PgDump.BackupFailure("pg_dump exited with 1");
                    }))
        .isInstanceOf(PgDump.BackupFailure.class)
        .hasMessage("pg_dump exited with 1");

    assertThat(s3.listMultipartUploads(r -> r.bucket(bucket)).uploads()).isEmpty();
    assertThat(s3.listObjectsV2(r -> r.bucket(bucket)).keyCount()).isZero();
  }

  @Test
  void aMissingBucketIsAFailureWhenNotAskedToCreateIt() {
    assertThatThrownBy(() ->
            new S3StreamUploader(s3, "missing-" + UUID.randomUUID(), PART, false)
                .upload("ledger.sql", new ByteArrayInputStream(new byte[10]), () -> {}))
        .isInstanceOf(PgDump.BackupFailure.class)
        .hasMessageStartingWith("S3 multipart upload could not start");
  }
}
