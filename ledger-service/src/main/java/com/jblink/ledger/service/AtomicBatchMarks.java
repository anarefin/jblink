package com.jblink.ledger.service;

import java.util.List;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;

/**
 * The marks of an atomic bulk batch (03 §11 BK-4, 04 §6; Jblink {@code atomic-batch-failed:} and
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

  /**
   * Starts tracking queued async atomic batch {@code batchId} of {@code size} items (Jblink {@code
   * trackQueuedAtomicBatch}), before any of them is queued: the worker then reports it once all
   * have landed (BK-6).
   */
  void track(String tenantId, String batchId, int size);

  /**
   * Counts one item of a tracked batch as recorded, with the queued rows it is about to enqueue
   * ({@code tasks}; none for an item applied synchronously). A queued item is registered before it
   * is enqueued, a sync one after it applied. Does nothing for an untracked batch.
   */
  void register(String tenantId, String batchId, List<String> tasks);

  /**
   * Counts queued row {@code task} (or nothing, when {@code null}) of a tracked batch as landed
   * (Jblink {@code reportLandedQueuedAtomicBatch}).
   *
   * @return the batch size when every item is recorded, every task has landed, the batch has not
   *     failed, and this caller is the first to see it; the caller then reports the batch
   */
  OptionalInt landed(String tenantId, String batchId, @Nullable String task);
}
