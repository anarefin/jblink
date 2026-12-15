package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.transaction.*} (09 §1.1). Later tickets add their settings here.
 *
 * @param lockWaitTimeout how long a request waits for its balance locks before 423 ({@code
 *     JBLINK_TRANSACTION_LOCK_WAIT_TIMEOUT})
 * @param lockDuration the lease of each balance lock ({@code JBLINK_TRANSACTION_LOCK_DURATION})
 * @param idempotentReplay a repeated reference with the same request replays the stored row (D-13);
 *     off, it is Jblink's 409 {@code TXN_DUPLICATE_REFERENCE}
 */
@ConfigurationProperties("ledger.transaction")
public record TransactionProperties(
    @DefaultValue("3s") Duration lockWaitTimeout,
    @DefaultValue("5m") Duration lockDuration,
    @DefaultValue("true") boolean idempotentReplay) {

  public TransactionProperties {
    if (lockWaitTimeout.isNegative() || lockDuration.isNegative() || lockDuration.isZero()) {
      throw new IllegalArgumentException(
          "ledger.transaction.lock-wait-timeout must be >= 0 and lock-duration > 0");
    }
  }
}
