package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.bulk.*} (03 §11, 04 §9).
 *
 * @param maxItems items one request may carry (BK-1: 10,000); bounds the memory of one request
 * @param asyncMaxConcurrent async batches one node runs at once (BK-6: 100); beyond, 429
 * @param markTtl how long an atomic batch's failed and rolled-back marks are kept; it must outlast
 *     the batch's queued items, retries included (Blnk {@code atomicBatchMarkTTL}, 7 days)
 */
@ConfigurationProperties("ledger.bulk")
public record BulkProperties(
    @DefaultValue("10000") int maxItems,
    @DefaultValue("100") int asyncMaxConcurrent,
    @DefaultValue("7d") Duration markTtl) {

  public BulkProperties {
    if (maxItems < 1 || asyncMaxConcurrent < 1 || markTtl.isNegative() || markTtl.isZero()) {
      throw new IllegalArgumentException(
          "ledger.bulk.max-items and async-max-concurrent must be >= 1 and mark-ttl > 0");
    }
  }
}
