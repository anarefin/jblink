package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The transaction hash chain under {@code ledger.transaction.hashchain.*} (ticket 32; 03 §13, 09
 * §1.1 {@code JBLINK_TRANSACTION_HASHCHAIN_*}). The sealing job runs on worker instances only.
 *
 * @param enabled whether the sealing job runs; off, rows keep null chain columns
 * @param pollInterval how often the job ticks
 * @param batchSize rows sealed per database transaction
 * @param trailingDelay only rows created longer ago than this are sealed, so a row that commits
 *     late is not skipped by a later one
 * @param lockAtMostFor how long the ShedLock lock survives a node that died mid-tick
 * @param verifyInterval how often a tick also verifies every tenant's chain (jledger 07, D-107); 0
 *     verifies on every tick
 */
@ConfigurationProperties("ledger.transaction.hashchain")
public record HashChainProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("5s") Duration pollInterval,
    @DefaultValue("1000") int batchSize,
    @DefaultValue("30s") Duration trailingDelay,
    @DefaultValue("10m") Duration lockAtMostFor,
    @DefaultValue("1h") Duration verifyInterval) {

  /** Jblink {@code maxBatchesPerTick}: one tick seals at most this many batches per tenant. */
  public static final int MAX_BATCHES_PER_TICK = 50;

  public HashChainProperties {
    if (batchSize < 1) {
      throw new IllegalArgumentException("ledger.transaction.hashchain.batch-size must be >= 1");
    }
    if (pollInterval.isNegative() || pollInterval.isZero()) {
      throw new IllegalArgumentException("ledger.transaction.hashchain.poll-interval must be > 0");
    }
    if (verifyInterval.isNegative()) {
      throw new IllegalArgumentException(
          "ledger.transaction.hashchain.verify-interval must be >= 0");
    }
    if (trailingDelay.isNegative() || lockAtMostFor.isNegative() || lockAtMostFor.isZero()) {
      throw new IllegalArgumentException(
          "ledger.transaction.hashchain.trailing-delay must be >= 0 and lock-at-most-for > 0");
    }
  }
}
