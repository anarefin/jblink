package com.jblink.ledger.service.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.ChainStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The {@code ledger.chain.*} gauges (09 §2, 03 §13): one series each for the ledger's chain. */
class ChainMetricsTest {

  static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
  static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @Test
  void theGaugesAreZeroUntilTheFirstTick() {
    MeterRegistry registry = new SimpleMeterRegistry();
    new ChainMetrics(registry, CLOCK);

    assertThat(gauge(registry, ChainMetrics.HEAD_SEQ)).isZero();
    assertThat(gauge(registry, ChainMetrics.BACKLOG)).isZero();
    assertThat(gauge(registry, ChainMetrics.LAG_SECONDS)).isZero();
    assertThat(registry.get(ChainMetrics.BACKLOG).gauges()).singleElement();
  }

  @Test
  void aTickRecordsTheHeadTheBacklogAndTheLag() {
    MeterRegistry registry = new SimpleMeterRegistry();
    ChainMetrics metrics = new ChainMetrics(registry, CLOCK);

    metrics.record(new ChainStatus(12, NOW.minusSeconds(40), 3));

    assertThat(gauge(registry, ChainMetrics.HEAD_SEQ)).isEqualTo(12);
    assertThat(gauge(registry, ChainMetrics.BACKLOG)).isEqualTo(3);
    assertThat(gauge(registry, ChainMetrics.LAG_SECONDS)).isEqualTo(40);
  }

  @Test
  void aLaterRecordReplacesTheValuesAndACaughtUpChainHasNoLag() {
    MeterRegistry registry = new SimpleMeterRegistry();
    ChainMetrics metrics = new ChainMetrics(registry, CLOCK);
    metrics.record(new ChainStatus(12, NOW.minusSeconds(40), 3));
    // A caught-up chain has no lag, however long ago it last advanced.
    metrics.record(new ChainStatus(15, NOW.minusSeconds(90), 0));

    assertThat(gauge(registry, ChainMetrics.HEAD_SEQ)).isEqualTo(15);
    assertThat(gauge(registry, ChainMetrics.BACKLOG)).isZero();
    assertThat(gauge(registry, ChainMetrics.LAG_SECONDS)).isZero();
  }

  // Jledger 07 (D-107): the verify status is 1 until a verification fails, and the last one wins.
  @Test
  void theVerifyStatusFollowsTheLastVerification() {
    MeterRegistry registry = new SimpleMeterRegistry();
    ChainMetrics metrics = new ChainMetrics(registry, CLOCK);
    assertThat(gauge(registry, ChainMetrics.VERIFY_STATUS)).isEqualTo(1);

    metrics.recordVerification(new ChainReport(false, 1, "h", 2L, "txn_2", "hash mismatch"));
    assertThat(gauge(registry, ChainMetrics.VERIFY_STATUS)).isZero();

    metrics.recordVerification(new ChainReport(true, 3, "h", null, null, null));
    assertThat(gauge(registry, ChainMetrics.VERIFY_STATUS)).isEqualTo(1);
  }

  private static double gauge(MeterRegistry registry, String name) {
    return registry.get(name).gauge().value();
  }
}
