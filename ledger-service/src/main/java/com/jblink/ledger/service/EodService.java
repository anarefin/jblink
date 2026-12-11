package com.jblink.ledger.service;

import com.jblink.ledger.service.model.EodRun;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/**
 * End of day (jledger 17, Q11, spec Phase 5 item 1): immutable EOD balance snapshots for a business
 * date in the business timezone, then the integrity check (the snapshots' balances sum to zero per
 * currency and the hash chain verifies), stored in {@code eod_runs} and emitted as {@code
 * ledger.eod.completed} or {@code ledger.eod.integrity_failed}.
 */
public interface EodService {

  /** What {@link #close} did. */
  record Outcome(EodRun run, int written, boolean ranNow) {}

  /**
   * Closes {@code businessDate}. A date already closed is not run again: the stored run comes back
   * with {@code ranNow = false}.
   *
   * @param batchSize balances per snapshot statement
   */
  Outcome close(LocalDate businessDate, int batchSize);

  /** The ledger's latest closed business date, if any. */
  Optional<LocalDate> lastClosed();

  /**
   * When the ledger opened: the creation of the general ledger, which the baseline migration seeds.
   * Empty before the migration ran.
   */
  Optional<Instant> openedAt();

  /** The ledger's run for {@code businessDate}, if it ran. */
  Optional<EodRun> find(LocalDate businessDate);
}
