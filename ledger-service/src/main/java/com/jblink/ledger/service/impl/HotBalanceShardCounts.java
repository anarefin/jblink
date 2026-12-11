package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.BalanceShardRepository;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads a balance's shard count in its own read-only transaction (jledger 14, D-114), which binds
 * {@code app.tenant_id} (07 §2). Split out of {@link HotBalanceLocks} so the call goes through the
 * Spring proxy.
 */
@Component
class HotBalanceShardCounts {

  private final BalanceShardRepository shards;

  HotBalanceShardCounts(BalanceShardRepository shards) {
    this.shards = shards;
  }

  /** The shard count of a hot balance, or empty when the balance is not hot. */
  @Transactional(readOnly = true)
  public Optional<Integer> load(String balanceId) {
    return Optional.ofNullable(shards.shardCount(balanceId));
  }
}
