package com.jblink.ledger.app.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

/** 09 §2: readiness {@code outboxLag} follows the {@code ledger.outbox.lag} timer. */
class OutboxLagHealthIndicatorTest {

  final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  final OutboxLagHealthIndicator indicator =
      new OutboxLagHealthIndicator(meters, Duration.ofMinutes(1));

  @Test
  void upWithoutDeliveries() {
    assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
  }

  @Test
  void upWhileDeliveriesAreFast() {
    meters.timer("ledger.outbox.lag", "event_type", "ENQUEUE").record(Duration.ofSeconds(2));
    assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
  }

  @Test
  void downOnceAnEventOfAnyTypeTookLongerThanTheThreshold() {
    meters.timer("ledger.outbox.lag", "event_type", "ENQUEUE").record(Duration.ofSeconds(2));
    meters.timer("ledger.outbox.lag", "event_type", "MONITOR_EVAL").record(Duration.ofMinutes(3));
    assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN);
    assertThat(indicator.health().getDetails()).containsEntry("threshold_ms", 60_000L);
  }
}
