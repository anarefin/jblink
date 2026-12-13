package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.LedgerEventSequencer;
import com.jblink.ledger.service.config.EventSequencerProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * The {@link LedgerEventSequencer} (ADR 0006). One batch is one transaction ({@link
 * LedgerEventSequencerSteps#batch}): lock the counter row, move up to {@code batch-size} committed
 * inbox rows to {@code ledger_events} in commit order with the next seqs, store the last seq. The
 * counter lock keeps two sequencers (the job on one node, a feed read on another) from giving out
 * the same seqs; it is never taken by a posting.
 *
 * <p>Order is commit order when Postgres records commit timestamps ({@code
 * track_commit_timestamp=on}). Without them the sequencer falls back to xid order and logs a
 * warning once: seqs stay gap-free, but two dependent changes may then be ordered by when they
 * started instead of when they committed.
 *
 * <p>Metrics: timer {@value #LAG} (commit to seq, of the earliest event of each batch) and gauge
 * {@value #INBOX_DEPTH} (events left waiting after the last run).
 */
@Service
class LedgerEventSequencerImpl implements LedgerEventSequencer {

  static final String LAG = "ledger.events.sequencer.lag";
  static final String INBOX_DEPTH = "ledger.events.inbox.depth";

  private static final Logger log = LoggerFactory.getLogger(LedgerEventSequencerImpl.class);

  private final LedgerEventSequencerSteps steps;
  private final EventSequencerProperties properties;
  private final Clock clock;
  private final Timer lag;
  private final AtomicLong depth = new AtomicLong();
  private volatile @Nullable Boolean byCommitTime;

  LedgerEventSequencerImpl(
      LedgerEventSequencerSteps steps,
      EventSequencerProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    this.steps = steps;
    this.properties = properties;
    this.clock = clock;
    MeterRegistry registry = meters.getIfAvailable(() -> Metrics.globalRegistry);
    this.lag = LedgerMetrics.timer(registry, LAG);
    Gauge.builder(INBOX_DEPTH, depth, AtomicLong::get)
        .description("committed events still waiting for their seq")
        .register(registry);
  }

  @Override
  public long drain() {
    boolean commitOrder = commitOrder();
    long sequenced = 0;
    for (int i = 0; i < properties.maxBatches(); i++) {
      LedgerEventSequencerSteps.Outcome batch = steps.batch(properties.batchSize(), commitOrder);
      sequenced += batch.sequenced();
      Instant earliest = batch.earliestCommit();
      if (earliest != null) {
        lag.record(Duration.between(earliest, clock.instant()).abs());
      }
      if (batch.taken() < properties.batchSize()) {
        depth.set(0);
        return sequenced;
      }
    }
    depth.set(steps.inboxDepth());
    return sequenced;
  }

  /** Whether to order by commit time; asks Postgres once. */
  private boolean commitOrder() {
    Boolean known = byCommitTime;
    if (known == null) {
      known = steps.tracksCommitTimestamps();
      if (!known) {
        log.warn(
            "track_commit_timestamp is off: ledger events get their seqs in xid order, not commit"
                + " order. Set track_commit_timestamp=on in postgresql.conf (ADR 0006).");
      }
      byCommitTime = known;
    }
    return known;
  }
}
