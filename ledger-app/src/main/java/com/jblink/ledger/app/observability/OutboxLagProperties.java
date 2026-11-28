package com.jblink.ledger.app.observability;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.outbox.lag-threshold} (09 §2), bound apart from the relay's own {@code
 * ledger.outbox.*} settings: readiness goes DOWN once an outbox event took longer than this from
 * commit to delivery.
 */
@ConfigurationProperties("ledger.outbox")
public record OutboxLagProperties(@DefaultValue("5m") Duration lagThreshold) {

  public OutboxLagProperties {
    if (lagThreshold.isNegative() || lagThreshold.isZero()) {
      throw new IllegalArgumentException("ledger.outbox.lag-threshold must be positive");
    }
  }
}
