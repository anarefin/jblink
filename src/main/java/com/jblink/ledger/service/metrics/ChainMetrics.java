package com.jblink.ledger.service.metrics;

import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.ChainStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;

/**
 * The hash chain gauges (09 §2, 03 §13): {@value #BACKLOG} (unsealed rows past the trailing delay),
 * {@value #HEAD_SEQ} (sealed rows, {@code chain_state.last_seq}) and {@value #LAG_SECONDS} (how
 * long a chain with a backlog has not advanced; 0 when caught up), each 0 until the first sealing
 * tick.
 *
 * <p>{@value #VERIFY_STATUS} (jledger 07, D-107) is the last scheduled chain verification: 1 when
 * the chain matched, 0 on a mismatch, 1 when none has been verified yet.
 */
public final class ChainMetrics {

  public static final String BACKLOG = "ledger.chain.backlog";
  public static final String HEAD_SEQ = "ledger.chain.head_seq";
  public static final String LAG_SECONDS = "ledger.chain.lag_seconds";
  public static final String VERIFY_STATUS = "ledger.chain.verify_status";

  private record Values(long backlog, long headSeq, double lagSeconds) {}

  private final Clock clock;
  private final AtomicReference<Values> chain = new AtomicReference<>(new Values(0, 0, 0));
  private final AtomicReference<Double> verified = new AtomicReference<>(1d);

  public ChainMetrics(MeterRegistry registry, Clock clock) {
    this.clock = clock;
    gauge(registry, BACKLOG, Values::backlog);
    gauge(registry, HEAD_SEQ, Values::headSeq);
    gauge(registry, LAG_SECONDS, Values::lagSeconds);
    Gauge.builder(VERIFY_STATUS, verified, AtomicReference::get).register(registry);
  }

  /** Records a scheduled chain verification: 1 when it matched, 0 on a mismatch. */
  public void recordVerification(ChainReport report) {
    verified.set(report.verified() ? 1d : 0d);
  }

  /** Records the chain after a sealing tick. */
  public void record(ChainStatus status) {
    double lag =
        status.backlog() == 0
            ? 0
            : Math.max(0, Duration.between(status.updatedAt(), clock.instant()).toMillis() / 1000d);
    chain.set(new Values(status.backlog(), status.headSeq(), lag));
  }

  private void gauge(MeterRegistry registry, String name, ToDoubleFunction<Values> f) {
    Gauge.builder(name, chain, c -> f.applyAsDouble(c.get())).register(registry);
  }
}
