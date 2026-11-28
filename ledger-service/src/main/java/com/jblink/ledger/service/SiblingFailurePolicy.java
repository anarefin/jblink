package com.jblink.ledger.service;

import org.jspecify.annotations.Nullable;

/**
 * What a coalesced batch (04 §3.5 step 4) does with a sibling whose own checks failed: reject it on
 * its own (03 §14), or leave it QUEUED so its own task meets the failure policy later. The queue
 * module supplies the ticket 15 decision, so a sibling gets the outcome its own first try would
 * have had; without that bean every failing sibling is left queued.
 */
@FunctionalInterface
public interface SiblingFailurePolicy {

  /** Leave every failing sibling for its own task. */
  SiblingFailurePolicy LEAVE_QUEUED = (tenantId, failure) -> null;

  /**
   * A rejection to write in the batch.
   *
   * @param reason the stored {@code jblink_rejection_reason}
   * @param reasonTag the bounded {@code ledger.transaction.rejected.total} reason tag
   */
  record Rejection(String reason, String reasonTag) {}

  /** The rejection for {@code failure}, or {@code null} to leave the sibling queued. */
  @Nullable Rejection onSiblingFailure(String tenantId, RuntimeException failure);
}
