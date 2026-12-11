package com.jblink.ledger.service;

import com.jblink.ledger.service.model.Balance;

/**
 * Hot-balance maintenance (jledger 15, Q12, D-115.1, D-115.2): turning an existing balance hot, and
 * the shard rebalancer that keeps a hot balance's shards level.
 */
public interface HotBalanceService {

  /** The reference prefix of every rebalance transfer. */
  String REBALANCE_REFERENCE_PREFIX = "internal.rebalance.";

  /**
   * Makes the bound tenant's balance {@code balanceId} hot with {@code shardCount} shards, moving
   * its current amounts into them: the aggregate is unchanged.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code BAL_VALIDATION_ERROR}
   *     when {@code shardCount} is not one of 8, 16, 32, 64
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ConflictException {@code BAL_ALREADY_HOT} or {@code
   *     BAL_HAS_INFLIGHT}
   * @throws com.jblink.ledger.common.exception.ResourceLockedException {@code GEN_RESOURCE_LOCKED}
   *     when the balance lock was not acquired in time
   */
  Balance convert(String balanceId, int shardCount);

  /**
   * Levels every hot balance of the bound tenant whose shard skew is at least the configured
   * threshold, one internal zero-sum transfer per balance, and records each balance's skew.
   *
   * @return the rebalance transfers written
   */
  int rebalanceTenant();

  /** {@link #rebalanceTenant} for every tenant (the leader-elected job). */
  int rebalanceAllTenants();
}
