package com.jblink.ledger.service;

import com.jblink.ledger.service.model.EodRun;
import java.time.LocalDate;
import java.util.Optional;

/**
 * End of day for the bound tenant (jledger 17, Q11, spec Phase 5 item 1): immutable EOD balance
 * snapshots for a business date in the tenant's timezone, then the integrity check (the snapshots'
 * balances sum to zero per currency and the hash chain verifies), stored in {@code eod_runs} and
 * emitted as {@code ledger.eod.completed} or {@code ledger.eod.integrity_failed}.
 */
public interface EodService {

  /** What {@link #close} did. */
  record Outcome(EodRun run, int written, boolean ranNow) {}

  /**
   * Closes {@code businessDate} for the bound tenant. A date already closed is not run again: the
   * stored run comes back with {@code ranNow = false}.
   *
   * @param batchSize balances per snapshot statement
   */
  Outcome close(LocalDate businessDate, int batchSize);

  /** The bound tenant's latest closed business date, if any. */
  Optional<LocalDate> lastClosed();

  /** The bound tenant's run for {@code businessDate}, if it ran. */
  Optional<EodRun> find(LocalDate businessDate);
}
