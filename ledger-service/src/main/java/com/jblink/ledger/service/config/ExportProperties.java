package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * CSV exports to MinIO/S3 under {@code ledger.export.*} (jledger 17, Q11, spec Phase 5 item 2).
 *
 * @param endpoint the S3 endpoint; MinIO from docker-compose by default
 * @param region the S3 region
 * @param bucket the bucket the exports go to, created on first use when missing
 * @param accessKey the S3 access key
 * @param secretKey the S3 secret key
 * @param pathStyle path-style addressing ({@code <endpoint>/<bucket>/<key>}), as MinIO needs
 * @param prefix the key prefix; keys are {@code <prefix>/<tenant>/<export id>/<kind>.csv}
 * @param afterEod whether each passed EOD run exports its business date
 * @param partSize the multipart upload part size: the memory one running export holds (at least
 *     5MB, the S3 minimum)
 * @param maxRangeDays the longest date range one export covers
 * @param staleAfter how long an export may stay pending or running before the recovery sweep marks
 *     it failed (its node died); longer than the slowest export
 */
@ConfigurationProperties("ledger.export")
public record ExportProperties(
    @DefaultValue("http://localhost:9000") String endpoint,
    @DefaultValue("us-east-1") String region,
    @DefaultValue("jblink-exports") String bucket,
    @DefaultValue("") String accessKey,
    @DefaultValue("") String secretKey,
    @DefaultValue("true") boolean pathStyle,
    @DefaultValue("exports") String prefix,
    @DefaultValue("false") boolean afterEod,
    @DefaultValue("8MB") DataSize partSize,
    @DefaultValue("366") int maxRangeDays,
    @DefaultValue("1h") Duration staleAfter) {

  public ExportProperties {
    if (partSize.toBytes() < DataSize.ofMegabytes(5).toBytes()) {
      throw new IllegalArgumentException("ledger.export.part-size must be at least 5MB");
    }
    if (staleAfter.isNegative() || staleAfter.isZero()) {
      throw new IllegalArgumentException("ledger.export.stale-after must be positive");
    }
    if (maxRangeDays < 1) {
      throw new IllegalArgumentException("ledger.export.max-range-days must be >= 1");
    }
    if (bucket.isBlank()) {
      throw new IllegalArgumentException("ledger.export.bucket must not be blank");
    }
  }
}
