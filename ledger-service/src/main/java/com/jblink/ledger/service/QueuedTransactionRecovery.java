package com.jblink.ledger.service;

import com.jblink.ledger.service.model.RecoveryRun;
import java.time.Duration;

/**
 * Stuck-transaction recovery (04 §6), a port of Jblink {@code queue_recovery.go}: QUEUED parents
 * older than a threshold with no child (their task was lost in Redis, or never delivered) are
 * replayed through the normal worker executor, or rejected.
 */
public interface QueuedTransactionRecovery {

  /**
   * {@code POST /transactions/recover}: recovers the stuck rows of the bound tenant only.
   *
   * @param threshold how old a QUEUED row must be; at least {@code
   *     ledger.recovery.minimum-threshold} (2m)
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_VALIDATION_ERROR}
   *     when {@code threshold} is below the minimum
   */
  RecoveryRun recoverBoundTenant(Duration threshold);

  /** The scheduled job: every tenant, with {@code ledger.recovery.stuck-threshold}. */
  RecoveryRun recoverAllTenants();
}
