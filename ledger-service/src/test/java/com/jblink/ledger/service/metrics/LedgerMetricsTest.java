package com.jblink.ledger.service.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

/** 09 §2: {@code ledger.} names, tagged only with what the caller passes. */
class LedgerMetricsTest {

  @Test
  void aCounterCarriesExactlyItsOwnTags() {
    MeterRegistry registry = new SimpleMeterRegistry();

    LedgerMetrics.counter(registry, "ledger.transaction.total", "status", "applied");

    assertThat(registry.get("ledger.transaction.total").counter().getId().getTags())
        .extracting(t -> t.getKey() + "=" + t.getValue())
        .containsExactly("status=applied");
  }

  @Test
  void aTimerCarriesExactlyItsOwnTags() {
    MeterRegistry registry = new SimpleMeterRegistry();

    LedgerMetrics.timer(registry, "ledger.transaction.duration", "path", "direct");

    assertThat(registry.get("ledger.transaction.duration").timer().getId().getTags())
        .extracting(t -> t.getKey() + "=" + t.getValue())
        .containsExactly("path=direct");
  }

  @Test
  void anUntaggedCounterHasNoTags() {
    MeterRegistry registry = new SimpleMeterRegistry();

    LedgerMetrics.counter(registry, "ledger.balance.created.total").increment();

    assertThat(registry.get("ledger.balance.created.total").counter().getId().getTags()).isEmpty();
  }

  @Test
  void namesMustStartWithTheLedgerPrefix() {
    MeterRegistry registry = new SimpleMeterRegistry();

    assertThatThrownBy(() -> LedgerMetrics.counter(registry, "transaction.total"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ledger.");
    assertThatThrownBy(() -> LedgerMetrics.timer(registry, "ledger."))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
