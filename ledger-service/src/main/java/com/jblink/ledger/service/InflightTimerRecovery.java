package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightTimer;
import java.time.Instant;
import java.util.List;

/**
 * The durable side of inflight timers (04 §5; ticket 21), the hook for the sweeper (ticket 17). The
 * {@code inflight_expiry_date} / {@code inflight_commit_date} columns are the record of every
 * timer, so a timer Redis lost is rebuilt from Postgres: an INFLIGHT row whose date has passed and
 * that has no resolving child (no VOID child and something left to commit) is still owed its timer.
 * Both methods work on the bound tenant (RLS); iterate the tenants to sweep them all.
 */
public interface InflightTimerRecovery {

  /** Up to {@code limit} timers due at or before {@code dueBy} whose hold is still unresolved. */
  List<InflightTimer> overdue(Instant dueBy, int limit);

  /**
   * Hands every {@link #overdue} timer back to the {@link InflightTimerScheduler} (bypassing its
   * dedup); a timer that is in fact still queued fires twice, and the second is a no-op.
   *
   * @return how many timers were rescheduled; 0 when no scheduler is configured
   */
  int requeueOverdue(Instant dueBy, int limit);
}
