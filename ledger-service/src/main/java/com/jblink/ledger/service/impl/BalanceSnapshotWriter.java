package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.BalanceSnapshotRepository;
import java.time.Instant;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * One batch of snapshots in its own REPEATABLE READ transaction (03 §12), so each balance's sums
 * and its {@code last_tx_seq} come from the same database snapshot. Every writer of a balance holds
 * its lock and commits the row with the balance update, so no APPLIED row of that balance below
 * {@code last_tx_seq} can commit later.
 */
@Component
class BalanceSnapshotWriter {

  private final BalanceSnapshotRepository snapshots;

  BalanceSnapshotWriter(BalanceSnapshotRepository snapshots) {
    this.snapshots = snapshots;
  }

  /** One batch's outcome: balances read, the last balance row id, snapshots written. */
  record Outcome(int balances, long lastId, int written) {}

  @Transactional(isolation = Isolation.REPEATABLE_READ)
  public Outcome batch(long afterId, int limit, Instant now) {
    BalanceSnapshotRepository.Batch batch = snapshots.takeBatch(afterId, limit, now);
    return new Outcome(batch.balances(), batch.lastId(), batch.written());
  }
}
