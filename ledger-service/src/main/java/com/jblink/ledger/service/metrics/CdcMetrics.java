package com.jblink.ledger.service.metrics;

import com.jblink.ledger.service.CdcSlotService;
import com.jblink.ledger.service.model.CdcSlot;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.binder.BaseUnits;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The CDC gauges (jledger 18, D-118.2), read from the replication slot Debezium streams from:
 * {@value #LAG} (WAL bytes the slot holds that Debezium has not confirmed) and {@value #ACTIVE} (1
 * while Debezium is connected, else 0). Both are NaN when the slot does not exist, that is without
 * the {@code cdc} compose profile, so no CDC alert fires there. Scrapes read the slot at most once
 * every {@link #CACHE}.
 */
@Component
public class CdcMetrics {

  public static final String LAG = "ledger.cdc.slot.lag";
  public static final String ACTIVE = "ledger.cdc.slot.active";

  static final Duration CACHE = Duration.ofSeconds(5);

  private final CdcSlotService slots;
  private final Clock clock;
  private Optional<CdcSlot> last = Optional.empty();
  private Instant readAt = Instant.EPOCH;

  public CdcMetrics(CdcSlotService slots, Clock clock, ObjectProvider<MeterRegistry> registry) {
    this.slots = slots;
    this.clock = clock;
    MeterRegistry meters = registry.getIfAvailable(() -> Metrics.globalRegistry);
    Gauge.builder(LAG, this, m -> m.read().map(s -> (double) s.lagBytes()).orElse(Double.NaN))
        .baseUnit(BaseUnits.BYTES)
        .description("WAL the CDC replication slot holds that Debezium has not confirmed")
        .register(meters);
    Gauge.builder(ACTIVE, this, m -> m.read().map(s -> s.active() ? 1d : 0d).orElse(Double.NaN))
        .description("1 while Debezium is connected to the CDC replication slot, else 0")
        .register(meters);
  }

  private synchronized Optional<CdcSlot> read() {
    Instant now = clock.instant();
    if (!now.isBefore(readAt.plus(CACHE)) || now.isBefore(readAt)) {
      last = slots.slot();
      readAt = now;
    }
    return last;
  }
}
