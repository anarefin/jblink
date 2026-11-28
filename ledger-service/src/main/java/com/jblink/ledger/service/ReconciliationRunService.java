package com.jblink.ledger.service;

import java.util.List;

/**
 * The worker side of a reconciliation run (08 §5.3-5.4). A run is processed in steps of {@code
 * ledger.reconciliation.progress-interval} external transactions (or external groups for {@code
 * many_to_one}); each step records its matches and misses, stamps the matched internal transactions
 * (unless a dry run) and advances the checkpoint in one database transaction, so a step interrupted
 * by a crash leaves nothing behind and a restarted run resumes after the last checkpoint, without
 * double counting or matching an internal transaction twice.
 *
 * <p>Every method but {@link #openRuns} acts for the bound tenant.
 */
public interface ReconciliationRunService {

  /** An unfinished run and its tenant. */
  record OpenRun(String tenantId, String reconciliationId) {}

  /** Up to {@code limit} runs of any tenant still {@code started} or {@code in_progress}. */
  List<OpenRun> openRuns(int limit);

  /** Moves the run to {@code in_progress}; {@code false} when it is unknown or finished. */
  boolean begin(String reconciliationId);

  /**
   * Processes the next step of the run.
   *
   * @return {@code true} while more external transactions may remain; {@code false} once the run
   *     has nothing left (or is not {@code in_progress})
   */
  boolean processNext(String reconciliationId);

  /** Completes the run with its recorded counts and {@code completed_at}. */
  void complete(String reconciliationId);

  /** Marks the unfinished run {@code failed}. */
  void fail(String reconciliationId);
}
