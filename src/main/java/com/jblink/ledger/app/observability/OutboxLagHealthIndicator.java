package com.jblink.ledger.app.observability;

import com.jblink.ledger.service.outbox.OutboxRelay;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * The {@code outboxLag} readiness member (09 §2): DOWN when {@code ledger.outbox.lag} (the time
 * from an outbox event's commit to its delivery, ticket 13) has recently exceeded {@code
 * ledger.outbox.lag-threshold}. It reads the timers' decaying maximum, so it recovers on its own
 * once deliveries are fast again; with no deliveries recorded it is UP.
 */
public final class OutboxLagHealthIndicator implements HealthIndicator {

  public static final String NAME = "outboxLag";

  private final MeterRegistry meters;
  private final Duration threshold;

  public OutboxLagHealthIndicator(MeterRegistry meters, Duration threshold) {
    this.meters = meters;
    this.threshold = threshold;
  }

  @Override
  public Health health() {
    double maxMillis = 0;
    for (Timer timer : meters.find(OutboxRelay.LAG_METRIC).timers()) {
      maxMillis = Math.max(maxMillis, timer.max(TimeUnit.MILLISECONDS));
    }
    Health.Builder health = maxMillis > threshold.toMillis() ? Health.down() : Health.up();
    return health
        .withDetail("max_lag_ms", (long) maxMillis)
        .withDetail("threshold_ms", threshold.toMillis())
        .build();
  }
}
