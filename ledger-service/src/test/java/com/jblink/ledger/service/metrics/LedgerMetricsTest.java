package com.jblink.ledger.service.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

/** 09 §2: {@code ledger.} names, and a {@code tenant} tag only when it is opted in. */
class LedgerMetricsTest {

  @Test
  void theTenantTagIsDroppedByDefault() throws Exception {
    MeterRegistry registry = registry(false);

    TenantContext.callAs(
        "tnt_a",
        () -> LedgerMetrics.counter(registry, "ledger.transaction.total", "status", "applied"));

    assertThat(registry.get("ledger.transaction.total").counter().getId().getTags())
        .extracting(t -> t.getKey() + "=" + t.getValue())
        .containsExactly("status=applied");
  }

  @Test
  void theTenantTagIsKeptWhenEnabled() throws Exception {
    MeterRegistry registry = registry(true);

    TenantContext.callAs(
        "tnt_a",
        () -> LedgerMetrics.timer(registry, "ledger.transaction.duration", "path", "direct"));

    assertThat(registry.get("ledger.transaction.duration").tag("tenant", "tnt_a").timer())
        .isNotNull();
  }

  @Test
  void theSelfReconDriftCounterIsPerTenantByDefault() throws Exception {
    MeterRegistry registry = registry(false);

    TenantContext.callAs("tnt_a", () -> LedgerMetrics.counter(registry, "ledger.self_recon.drift"));

    assertThat(registry.get("ledger.self_recon.drift").tag("tenant", "tnt_a").counter())
        .isNotNull();
  }

  @Test
  void noTenantBoundMeansNoTenantTag() {
    MeterRegistry registry = registry(true);

    LedgerMetrics.counter(registry, "ledger.balance.created.total").increment();

    assertThat(registry.get("ledger.balance.created.total").counter().getId().getTags()).isEmpty();
  }

  @Test
  void otherMetersKeepTheirTenantTag() {
    MeterRegistry registry = registry(false);

    registry.counter("jvm.custom", "tenant", "x");

    assertThat(registry.get("jvm.custom").tag("tenant", "x").counter()).isNotNull();
  }

  @Test
  void namesMustStartWithTheLedgerPrefix() {
    MeterRegistry registry = registry(false);

    assertThatThrownBy(() -> LedgerMetrics.counter(registry, "transaction.total"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ledger.");
    assertThatThrownBy(() -> LedgerMetrics.timer(registry, "ledger."))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static MeterRegistry registry(boolean tenantTagEnabled) {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    registry.config().meterFilter(new TenantTagMeterFilter(tenantTagEnabled));
    return registry;
  }
}
