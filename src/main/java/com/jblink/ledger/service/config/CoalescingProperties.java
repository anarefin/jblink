package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The coalescing settings of {@code ledger.transaction.*} (04 §3.5, 09 §1.1), bound apart from
 * {@link TransactionProperties} under the same prefix.
 *
 * @param enableCoalescing a worker applies a leader's queued siblings with it in one lock and one
 *     database transaction ({@code JBLINK_TRANSACTION_ENABLE_COALESCING}); honoured when off (D-6)
 * @param batchSize the most transactions in one batch, leader included ({@code
 *     JBLINK_TRANSACTION_BATCH_SIZE}); 1 or less never coalesces; above {@link #MAX_BATCH_SIZE}
 *     fails start-up
 * @param disableBatchReferenceCheck check each batch member's reference on its own instead of
 *     prefetching them in one query ({@code JBLINK_TRANSACTION_DISABLE_BATCH_REFERENCE_CHECK})
 */
@ConfigurationProperties("ledger.transaction")
public record CoalescingProperties(
    @DefaultValue("true") boolean enableCoalescing,
    @DefaultValue("1000") int batchSize,
    @DefaultValue("false") boolean disableBatchReferenceCheck) {

  /** The hard cap of {@code batch-size} (09 §1.1). */
  public static final int MAX_BATCH_SIZE = 10_000;

  public CoalescingProperties {
    if (batchSize > MAX_BATCH_SIZE) {
      throw new IllegalArgumentException(
          "ledger.transaction.batch-size must be <= " + MAX_BATCH_SIZE + ", was " + batchSize);
    }
  }

  /** Whether a worker tries a batch at all. */
  public boolean coalesces() {
    return enableCoalescing && batchSize >= 2;
  }

  /** The defaults, for tests and tools. */
  public static CoalescingProperties defaults() {
    return new CoalescingProperties(true, 1000, false);
  }
}
