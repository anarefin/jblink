package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.LedgerEventRepository;
import com.jblink.ledger.persistence.repository.LedgerEventRepository.Batch;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database steps of the {@link LedgerEventSequencerImpl} (ADR 0006), each in a transaction of
 * its own: a feed read that runs the sequencer must not hold its own transaction meanwhile.
 */
@Component
class LedgerEventSequencerSteps {

  /**
   * The outcome of one batch.
   *
   * @param taken inbox rows taken
   * @param sequenced rows given a seq (the rest were replays of a key that has one)
   * @param earliestCommit the earliest commit time among the sequenced rows
   */
  record Outcome(long taken, long sequenced, @Nullable Instant earliestCommit) {}

  private final LedgerEventRepository events;

  LedgerEventSequencerSteps(LedgerEventRepository events) {
    this.events = events;
  }

  /**
   * One batch: lock the counter row, give up to {@code limit} committed inbox rows the next seqs in
   * commit order (xid order when {@code commitOrder} is false), store the last seq.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Outcome batch(int limit, boolean commitOrder) {
    long last = events.lockCounter();
    Batch batch = events.sequenceBatch(last, limit, commitOrder);
    if (batch.sequenced() > 0) {
      events.saveCounter(last + batch.sequenced());
    }
    return new Outcome(batch.taken(), batch.sequenced(), batch.earliestCommit());
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
  public boolean tracksCommitTimestamps() {
    return events.tracksCommitTimestamps();
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
  public long inboxDepth() {
    return events.inboxDepth();
  }
}
