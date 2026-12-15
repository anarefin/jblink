package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.persistence.repository.BalanceShardRepository.ShardRow;
import com.jblink.ledger.service.domain.BalanceAmounts;

/** What the hot-balance writers share about shard rows (jledger 14-15, D-114, D-115.2). */
final class HotShards {

  private HotShards() {}

  /** The committed and inflight totals of a locked shard. */
  static BalanceAmounts amounts(ShardRow s) {
    return new BalanceAmounts(
        s.creditBalance(), s.debitBalance(), s.inflightCreditBalance(), s.inflightDebitBalance());
  }

  /**
   * Fails a version-checked shard write that matched no row ({@code rows == 0}): another
   * transaction updated a shard of {@code balanceId} since it was read.
   */
  static void requireWritten(int rows, String balanceId) {
    if (rows == 0) {
      throw new ConflictException(
          ErrorCode.GEN_CONFLICT,
          "Optimistic locking failure: a shard of balance with ID '%s' was updated by another"
                  .formatted(balanceId)
              + " transaction");
    }
  }
}
