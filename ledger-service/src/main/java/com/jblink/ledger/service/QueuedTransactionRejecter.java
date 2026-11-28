package com.jblink.ledger.service;

import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TransactionTask;

/**
 * Gives a queued transaction its definite failed outcome (03 §14, 04 §3.4; Jblink {@code
 * RejectTransaction}). The partition worker's failure policy calls it once it decides to reject.
 */
public interface QueuedTransactionRejecter {

  /**
   * Binds the task's tenant and, in one database transaction, inserts the REJECTED queue copy
   * {@code <ref>_q} (the task's copy id, {@code meta_data.jblink_rejection_reason = reason}) and
   * its {@code WEBHOOK transaction.rejected} outbox event. No balance is written.
   *
   * @param reason the message stored as the rejection reason (Jblink messages and ids, no PII)
   * @param reasonTag the bounded {@code reason} tag of {@code ledger.transaction.rejected.total}
   * @throws RuntimeException when the write fails (nothing committed); the caller retries it
   */
  RejectionOutcome reject(TransactionTask task, String reason, String reasonTag);
}
