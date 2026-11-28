package com.jblink.ledger.service;

import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.TransactionTask;

/**
 * The partition worker's apply step (04 §3.3; 03 §2, §4; CG-2), a port of Jblink {@code
 * ProcessQueuedTransaction} for one task. The queue module calls it once per stream message and
 * acknowledges according to the outcome.
 */
public interface QueuedTransactionProcessor {

  /**
   * Binds the task's tenant, re-reads the QUEUED parent (the payload is never the source of truth)
   * and, unless a terminal child already exists, writes the queue copy {@code <ref>_q} (APPLIED, or
   * INFLIGHT when the parent's inflight flag is set) under the balance locks and version checks of
   * the sync path. Never throws for a processing outcome: failures come back as {@link
   * com.jblink.ledger.service.model.TaskOutcome.Kind#FAILED} with nothing committed.
   */
  TaskOutcome process(TransactionTask task);
}
