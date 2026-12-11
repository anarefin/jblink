package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.BalanceSnapshotRepository;
import com.jblink.ledger.persistence.repository.EodRunRepository;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The EOD snapshots of one tenant and business date (jledger 17, D-117.1), all in ONE REPEATABLE
 * READ transaction: every balance is read from the same database snapshot, so a posting that
 * commits mid-run is either in every balance it touches or in none, and the per-currency sums the
 * integrity check reads in that same transaction are exact. Each statement still handles only
 * {@code batchSize} balances, so memory stays constant. Each balance is snapshotted as of {@code
 * cutoff}, the end of the business date in the tenant's timezone: postings created after it (even
 * before the run) are left out ({@link BalanceSnapshotRepository#takeBatchAsOf}).
 */
@Component
@Transactional
class EodSnapshotWriter {

  /** The snapshots written now and the business date's per-currency sums. */
  record Result(int written, List<Sum> sums) {}

  /** Per currency: the sum of the snapshots' {@code balance} and how many there are. */
  record Sum(String currency, BigInteger sum, long snapshots) {}

  private final BalanceSnapshotRepository snapshots;
  private final EodRunRepository runs;

  EodSnapshotWriter(BalanceSnapshotRepository snapshots, EodRunRepository runs) {
    this.snapshots = snapshots;
    this.runs = runs;
  }

  @Transactional(isolation = Isolation.REPEATABLE_READ)
  public Result snapshot(LocalDate businessDate, Instant cutoff, int batchSize) {
    int written = 0;
    long after = 0;
    while (true) {
      BalanceSnapshotRepository.Batch batch =
          snapshots.takeBatchAsOf(after, batchSize, cutoff, businessDate);
      written += batch.written();
      after = batch.lastId();
      if (batch.balances() < batchSize) {
        break;
      }
    }
    return new Result(
        written,
        runs.sums(businessDate).stream()
            .map(s -> new Sum(s.currency(), s.sum(), s.snapshots()))
            .toList());
  }
}
