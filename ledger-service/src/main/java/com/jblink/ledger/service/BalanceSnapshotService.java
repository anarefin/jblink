package com.jblink.ledger.service;

/**
 * Daily balance snapshots (03 §12, 02 §2.9; Jblink {@code balance.go TakeBalanceSnapshots:610}): at
 * most one per balance per UTC day, each with its six sums and the latest APPLIED row.
 */
public interface BalanceSnapshotService {

  /** The default {@code batch_size} (05 §3). */
  int DEFAULT_BATCH_SIZE = 1000;

  /**
   * Snapshots every balance of the bound tenant, {@code batchSize} balances per database
   * transaction. Balances already snapshotted this UTC day are skipped.
   *
   * @return the snapshots written
   */
  int takeSnapshots(int batchSize);

  /** {@link #takeSnapshots} for the bound tenant on a background thread; returns at once. */
  void startSnapshots(int batchSize);
}
