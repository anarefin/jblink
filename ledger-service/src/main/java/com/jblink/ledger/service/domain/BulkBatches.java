package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.util.RedisKeys;
import org.jspecify.annotations.Nullable;

/** Names and messages of bulk batches (03 §11; ruling 9 for the Redis keys). */
public final class BulkBatches {

  /** The id prefix of a batch (ID-2). */
  public static final String PREFIX = "bulk";

  /** The rejection reason of a queued item whose atomic batch already failed (Jblink parity). */
  public static final String BATCH_FAILED = "another transaction in this atomic batch was rejected";

  /** The webhook event names (08 §1) are {@code bulk_transaction.<status>}. */
  public static final String EVENT_PREFIX = "bulk_transaction.";

  private BulkBatches() {}

  /** Whether {@code parentTransaction} is a batch id. */
  public static boolean isBatch(@Nullable String parentTransaction) {
    return parentTransaction != null && parentTransaction.startsWith(PREFIX + "_");
  }

  /** The lock that serializes a batch's queued items and its rollback. */
  public static String lock(String tenantId, String batchId) {
    return RedisKeys.atomicBatchLock(tenantId, batchId);
  }

  /** The mark of a failed atomic batch (BK-4 {@code atomic-batch:<tenant>:<batch>}, ruling 9). */
  public static String failedKey(String tenantId, String batchId) {
    return RedisKeys.atomicBatchFailed(tenantId, batchId);
  }

  /** The mark of a batch whose rollback is complete. */
  public static String rolledBackKey(String tenantId, String batchId) {
    return RedisKeys.atomicBatchRolledBack(tenantId, batchId);
  }

  /** The size and recorded-item count of a tracked queued async atomic batch (a hash). */
  public static String progressKey(String tenantId, String batchId) {
    return RedisKeys.atomicBatchProgress(tenantId, batchId);
  }

  /** The queued rows of a tracked batch that have not landed yet (a set). */
  public static String pendingKey(String tenantId, String batchId) {
    return RedisKeys.atomicBatchPending(tenantId, batchId);
  }

  /** The mark of a tracked batch reported as applied or inflight. */
  public static String reportedKey(String tenantId, String batchId) {
    return RedisKeys.atomicBatchReported(tenantId, batchId);
  }

  /**
   * Jblink {@code batchFailureMessage}: why an atomic batch failed and what its rollback did, built
   * after the rollback, so it reports reversals that happened.
   *
   * @param inflight the batch's top-level flag, which picks the wording when nothing was reversed
   */
  public static String atomicFailure(
      String error, boolean inflight, int refunded, int voided, @Nullable String rollbackError) {
    String rest = "; the remaining transactions will not be processed.";
    if (rollbackError != null) {
      return error + ". Failed to roll back all transactions: " + rollbackError;
    }
    if (refunded == 0 && voided == 0) {
      return error
          + (inflight
              ? ". Nothing from this batch was inflight yet, so nothing was voided"
              : ". Nothing from this batch had been applied, so nothing was refunded")
          + rest;
    }
    if (voided == 0) {
      return error
          + ". %d applied transaction(s) from this batch have been refunded".formatted(refunded)
          + rest;
    }
    if (refunded == 0) {
      return error
          + ". %d inflight transaction(s) from this batch have been voided".formatted(voided)
          + rest;
    }
    return error
        + (". %d applied transaction(s) from this batch have been refunded and %d inflight"
                + " transaction(s) voided")
            .formatted(refunded, voided)
        + rest;
  }

  /** BK-5 (Jblink parity): a non-atomic batch keeps what it applied. */
  public static String nonAtomicFailure(String error) {
    return error + ". Previous transactions were not rolled back.";
  }
}
