package com.jblink.ledger.integration.backup;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * {@code ledger.backup.*} (08 §9, 09 §1.1).
 *
 * @param dir where {@code GET /backup} writes, one sub-directory per UTC day ({@code
 *     JBLINK_BACKUP_DIR})
 * @param pgDumpCommand the {@code pg_dump} 18 executable, with any leading arguments; the
 *     connection is passed in the libpq environment, never here
 * @param timeout a dump running longer is killed and fails
 * @param s3 the {@code GET /backup-s3} target
 */
@ConfigurationProperties("ledger.backup")
public record BackupProperties(
    @DefaultValue("/var/lib/ledger/backups") Path dir,
    @DefaultValue("pg_dump") List<String> pgDumpCommand,
    @DefaultValue("1h") Duration timeout,
    @DefaultValue S3 s3) {

  /** S3's smallest part size other than the last one. */
  static final DataSize MIN_PART_SIZE = DataSize.ofMegabytes(5);

  public BackupProperties {
    pgDumpCommand = List.copyOf(pgDumpCommand);
    if (pgDumpCommand.isEmpty() || pgDumpCommand.getFirst().isBlank()) {
      throw new IllegalArgumentException("ledger.backup.pg-dump-command must not be empty");
    }
    if (!timeout.isPositive()) {
      throw new IllegalArgumentException("ledger.backup.timeout must be positive");
    }
  }

  /**
   * The S3 (or MinIO) bucket. Credentials come from the AWS default credential chain unless both
   * keys are set (from {@code JBLINK_AWS_ACCESS_KEY_ID} / {@code JBLINK_AWS_SECRET_ACCESS_KEY},
   * never from committed configuration).
   *
   * @param endpoint an S3-compatible endpoint such as MinIO's; empty for AWS ({@code
   *     JBLINK_S3_ENDPOINT})
   * @param bucket empty turns {@code /backup-s3} off ({@code JBLINK_S3_BUCKET_NAME})
   * @param region {@code JBLINK_S3_REGION}; empty uses the SDK's region chain, else {@code
   *     us-east-1}
   * @param pathStyle path-style addressing ({@code endpoint/bucket/key}), which MinIO needs
   * @param accessKeyId static credentials; never logged
   * @param secretAccessKey static credentials; never logged
   * @param prefix prepended to every object key
   * @param partSize the multipart part size, the most of a dump held in memory (at least 5MB)
   * @param createBucket create the bucket when it is missing (the laptop compose setup)
   */
  public record S3(
      @DefaultValue("") String endpoint,
      @DefaultValue("") String bucket,
      @DefaultValue("") String region,
      @DefaultValue("false") boolean pathStyle,
      @DefaultValue("") String accessKeyId,
      @DefaultValue("") String secretAccessKey,
      @DefaultValue("") String prefix,
      @DefaultValue("8MB") DataSize partSize,
      @DefaultValue("false") boolean createBucket) {

    public S3 {
      if (partSize.compareTo(MIN_PART_SIZE) < 0) {
        throw new IllegalArgumentException("ledger.backup.s3.part-size must be at least 5MB");
      }
    }

    static S3 defaults() {
      return new S3("", "", "", false, "", "", "", DataSize.ofMegabytes(8), false);
    }

    /** Whether {@code /backup-s3} has a bucket to write to. */
    public boolean enabled() {
      return !bucket.isBlank();
    }

    /** Whether static credentials are configured; otherwise the default chain applies. */
    boolean staticCredentials() {
      return !accessKeyId.isBlank() && !secretAccessKey.isBlank();
    }

    @Override
    public String toString() {
      return "S3[endpoint="
          + endpoint
          + ", bucket="
          + bucket
          + ", region="
          + region
          + ", pathStyle="
          + pathStyle
          + ", accessKeyId="
          + (accessKeyId.isEmpty() ? "" : "****")
          + ", secretAccessKey="
          + (secretAccessKey.isEmpty() ? "" : "****")
          + ", prefix="
          + prefix
          + ", partSize="
          + partSize
          + ", createBucket="
          + createBucket
          + "]";
    }
  }

  static BackupProperties defaults() {
    return new BackupProperties(
        Path.of("/var/lib/ledger/backups"), List.of("pg_dump"), Duration.ofHours(1), S3.defaults());
  }

  BackupProperties withDir(Path value) {
    return new BackupProperties(value, pgDumpCommand, timeout, s3);
  }

  BackupProperties withPgDumpCommand(List<String> value) {
    return new BackupProperties(dir, value, timeout, s3);
  }

  BackupProperties withTimeout(Duration value) {
    return new BackupProperties(dir, pgDumpCommand, value, s3);
  }

  BackupProperties withS3(S3 value) {
    return new BackupProperties(dir, pgDumpCommand, timeout, value);
  }
}
