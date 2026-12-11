package com.jblink.ledger.service.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.model.ChainStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The {@code ledger.chain.*} gauges (09 §2, 03 §13), with and without the tenant tag. */
class ChainMetricsTest {

  static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
  static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @Test
  void withTenantTagsEachTenantHasItsOwnGauges() {
    MeterRegistry registry = registry(true);
    ChainMetrics metrics = new ChainMetrics(registry, true, CLOCK);

    metrics.record(new ChainStatus("tnt_a", 12, NOW.minusSeconds(40), 3));
    metrics.record(new ChainStatus("tnt_b", 5, NOW.minusSeconds(90), 0));

    assertThat(gauge(registry, ChainMetrics.HEAD_SEQ, "tnt_a")).isEqualTo(12);
    assertThat(gauge(registry, ChainMetrics.BACKLOG, "tnt_a")).isEqualTo(3);
    assertThat(gauge(registry, ChainMetrics.LAG_SECONDS, "tnt_a")).isEqualTo(40);
    assertThat(gauge(registry, ChainMetrics.HEAD_SEQ, "tnt_b")).isEqualTo(5);
    // A caught-up chain has no lag, however long ago it last advanced.
    assertThat(gauge(registry, ChainMetrics.LAG_SECONDS, "tnt_b")).isZero();
  }

  @Test
  void aLaterRecordReplacesTheTenantsValues() {
    MeterRegistry registry = registry(true);
    ChainMetrics metrics = new ChainMetrics(registry, true, CLOCK);
    metrics.record(new ChainStatus("tnt_a", 12, NOW.minusSeconds(40), 3));
    metrics.record(new ChainStatus("tnt_a", 15, NOW, 0));

    assertThat(gauge(registry, ChainMetrics.HEAD_SEQ, "tnt_a")).isEqualTo(15);
    assertThat(gauge(registry, ChainMetrics.BACKLOG, "tnt_a")).isZero();
  }

  // Jledger 07 (D-107): untagged, the verify status is the worst tenant's: 0 once any is broken.
  @Test
  void withoutTenantTagsTheVerifyStatusIsTheWorstTenants() {
    MeterRegistry registry = registry(false);
    ChainMetrics metrics = new ChainMetrics(registry, false, CLOCK);
    assertThat(registry.get(ChainMetrics.VERIFY_STATUS).gauge().value()).isEqualTo(1);

    metrics.recordVerification(
        new com.jblink.ledger.service.model.ChainReport("tnt_a", true, 3, "h", null, null, null));
    metrics.recordVerification(
        new com.jblink.ledger.service.model.ChainReport(
            "tnt_b", false, 1, "h", 2L, "txn_2", "hash mismatch"));
    assertThat(registry.get(ChainMetrics.VERIFY_STATUS).gauge().value()).isZero();

    metrics.recordVerification(
        new com.jblink.ledger.service.model.ChainReport("tnt_b", true, 3, "h", null, null, null));
    assertThat(registry.get(ChainMetrics.VERIFY_STATUS).gauge().value()).isEqualTo(1);
  }

  // Without the tag, one series each: total backlog, total sealed rows, worst lag.
  @Test
  void withoutTenantTagsTheGaugesAggregateEveryTenant() {
    MeterRegistry registry = registry(false);
    ChainMetrics metrics = new ChainMetrics(registry, false, CLOCK);

    metrics.record(new ChainStatus("tnt_a", 12, NOW.minusSeconds(40), 3));
    metrics.record(new ChainStatus("tnt_b", 5, NOW.minusSeconds(90), 4));

    assertThat(registry.get(ChainMetrics.BACKLOG).gauges()).singleElement();
    assertThat(registry.get(ChainMetrics.BACKLOG).gauge().value()).isEqualTo(7);
    assertThat(registry.get(ChainMetrics.HEAD_SEQ).gauge().value()).isEqualTo(17);
    assertThat(registry.get(ChainMetrics.LAG_SECONDS).gauge().value()).isEqualTo(90);
    assertThat(registry.get(ChainMetrics.BACKLOG).gauge().getId().getTag("tenant")).isNull();
  }

  private static MeterRegistry registry(boolean tenantTags) {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    registry.config().meterFilter(new TenantTagMeterFilter(tenantTags));
    return registry;
  }

  private static double gauge(MeterRegistry registry, String name, String tenant) {
    return registry.get(name).tag(LedgerMetrics.TENANT_TAG, tenant).gauge().value();
  }
}
