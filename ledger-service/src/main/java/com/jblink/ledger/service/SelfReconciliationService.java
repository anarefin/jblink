package com.jblink.ledger.service;

import com.jblink.ledger.service.model.SelfReconReport;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The daily self-reconciliation (jledger 12, Q16, spec Phase 2 item 7, D-112.1): recomputes every
 * balance of the bound tenant from its transactions and compares the result with the stored credit,
 * debit, balance and inflight amounts (a hot balance is compared on its row plus its shards).
 *
 * <p>A clean run records {@code ledger.self_recon.completed} in {@code ledger_events} with the
 * counts. A run that finds drift records {@code ledger.self_recon.drift} listing the drifting
 * balance ids and amounts, and adds the number of drifting balances to the counter {@code
 * ledger.self_recon.drift} (tagged {@code tenant} when tenant tags are on; never any PII).
 */
public interface SelfReconciliationService {

  /** The most drifting balances one event lists; the counts always cover every one. */
  int MAX_EVENT_DRIFTS = 100;

  /**
   * One run for the bound tenant.
   *
   * @param scheduledFor the schedule fire this run answers, or {@code null} for a manual run. A
   *     fire is recorded at most once: a second run for the same fire writes no second event.
   */
  SelfReconReport run(@Nullable Instant scheduledFor);

  /**
   * The bound tenant's last schedule fire that ran (recorded by {@link #run} with a fire, in the
   * run's transaction), if any. The job starts the tenant's window there, so a fire missed while
   * every worker was down still runs once.
   */
  Optional<Instant> lastScheduledFire();
}
