package com.jblink.ledger.service.model;

import com.jblink.ledger.common.exception.ErrorCode;
import org.jspecify.annotations.Nullable;

/**
 * The answer to a bulk request (03 §11).
 *
 * @param status {@code applied}, {@code inflight}, {@code processing} (run_async) or {@code failed}
 * @param transactionCount the items processed; 0 for {@code processing} and {@code failed}
 * @param failure why a synchronous batch failed, else {@code null}
 */
public record BulkResult(
    String batchId, String status, int transactionCount, @Nullable Failure failure) {

  public static final String APPLIED = "applied";
  public static final String INFLIGHT = "inflight";
  public static final String PROCESSING = "processing";
  public static final String FAILED = "failed";

  /**
   * A failed batch: the failing item's code, and the sentence that says what happened to the rest
   * of the batch (Jblink {@code batchFailureMessage}).
   */
  public record Failure(ErrorCode code, String message) {}

  public static BulkResult failed(String batchId, Failure failure) {
    return new BulkResult(batchId, FAILED, 0, failure);
  }
}
