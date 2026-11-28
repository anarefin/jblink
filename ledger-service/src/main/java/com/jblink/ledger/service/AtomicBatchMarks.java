package com.jblink.ledger.service;

/**
 * The marks of an atomic bulk batch (03 §11 BK-4, 04 §6; Blnk {@code atomic-batch-failed:} and
 * {@code atomic-batch-reported:}), kept in Redis under {@code ledger:{tenant}:atomic-batch...}
 * (ruling 9) by an adapter in {@code ledger-queue}. A failed batch's queued items are rejected
 * instead of applied; a rolled-back batch has nothing left to reverse.
 */
public interface AtomicBatchMarks {

  /**
   * Marks {@code batchId} as failed; marking it again is not an error.
   *
   * @throws RuntimeException when the mark is not saved; the caller must not go on as if it were
   */
  void markFailed(String tenantId, String batchId);

  boolean isFailed(String tenantId, String batchId);

  /** Marks the batch's rollback complete; {@code true} for the first caller only. */
  boolean markRolledBack(String tenantId, String batchId);

  boolean isRolledBack(String tenantId, String batchId);
}
