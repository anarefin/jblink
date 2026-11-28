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

  // A hung pg_dump blocks the stream read; the timeout kills it and the upload is aborted.
  @Test
  void aHungDumpIsKilledAtTheTimeoutAndTheUploadAborted() throws java.io.IOException {
    String bucket = "hung-" + UUID.randomUUID();
    s3.createBucket(r -> r.bucket(bucket));
    java.nio.file.Path script = java.nio.file.Files.createTempFile("pg_dump-hung", ".sh");
    java.nio.file.Files.writeString(script, "#!/bin/sh\necho start\nsleep 60\necho never\n");
    java.nio.file.Files.setPosixFilePermissions(
        script, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    BackupProperties properties =
        BackupProperties.defaults()
            .withPgDumpCommand(java.util.List.of(script.toString()))
            .withTimeout(java.time.Duration.ofSeconds(1));
    PgConnection db = PgConnection.fromJdbcUrl("jdbc:postgresql://h/ledger", "u", "p");
    PgDumpBackupService service =
        new PgDumpBackupService(
            properties,
            db,
            new S3StreamUploader(s3, bucket, PART, false),
            java.time.Clock.systemUTC());
    long started = System.nanoTime();

    assertThatThrownBy(
            () -> service.backup(com.jblink.ledger.service.BackupService.Target.S3, "admin"))
        .hasMessage("error creating backup")
        .rootCause()
        .hasMessageContaining("pg_dump did not finish within PT1S");

    assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
        .isLessThan(java.time.Duration.ofSeconds(20));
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
