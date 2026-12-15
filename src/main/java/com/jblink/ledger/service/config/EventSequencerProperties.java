package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.events.sequencer.*} (ADR 0006): the event sequencer that gives committed events
 * their seqs.
 *
 * @param enabled run the leader-elected sequencer job on worker instances
 * @param interval the pause between two runs of the job
 * @param batchSize events given seqs per database transaction
 * @param maxBatches batches per run at most, so one run of a long backlog ends and lets the next
 *     instance take a turn
 * @param catchUpOnRead run the sequencer before every {@code GET /events}, so a reader sees every
 *     committed event at once instead of up to one interval later
 */
@ConfigurationProperties("ledger.events.sequencer")
public record EventSequencerProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("50ms") Duration interval,
    @DefaultValue("5000") int batchSize,
    @DefaultValue("20") int maxBatches,
    @DefaultValue("true") boolean catchUpOnRead) {

  public EventSequencerProperties {
    if (interval.isNegative() || interval.isZero()) {
      throw new IllegalArgumentException("ledger.events.sequencer.interval must be positive");
    }
    if (batchSize < 1) {
      throw new IllegalArgumentException("ledger.events.sequencer.batch-size must be >= 1");
    }
    if (maxBatches < 1) {
      throw new IllegalArgumentException("ledger.events.sequencer.max-batches must be >= 1");
    }
  }
}
