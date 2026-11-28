package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.bulk.inflight.*} (03 §7 IF-12, 04 §9).
 *
 * @param workers the pool one bulk commit or void runs its items on, 4 to 16 (Jblink {@code
 *     bulkInflightMaxWorkers}, 8); never more than the request has items
 * @param maxConcurrent the items all bulk requests of one node run at once; each holds at most one
 *     JDBC connection, so this is the guard against the pool (04 §9) and is capped at {@code
 *     spring.datasource.hikari.maximum-pool-size}
 */
@ConfigurationProperties("ledger.bulk.inflight")
public record BulkInflightProperties(
    @DefaultValue("8") int workers, @DefaultValue("16") int maxConcurrent) {

  public static final int MIN_WORKERS = 4;
  public static final int MAX_WORKERS = 16;

  public BulkInflightProperties {
    if (workers < MIN_WORKERS || workers > MAX_WORKERS || maxConcurrent < 1) {
      throw new IllegalArgumentException(
          "ledger.bulk.inflight.workers must be 4..16 and max-concurrent >= 1");
    }
  }

  /** The workers for a request of {@code items} items. */
  public int workersFor(int items) {
    return Math.max(1, Math.min(workers, items));
  }

  /** {@link #maxConcurrent} capped at the JDBC pool size {@code poolSize}. */
  public int permits(int poolSize) {
    return Math.max(1, Math.min(maxConcurrent, poolSize));
  }
}
