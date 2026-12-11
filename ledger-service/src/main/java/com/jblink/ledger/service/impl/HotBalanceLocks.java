package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.persistence.repository.BalanceShardRepository;
import com.jblink.ledger.service.domain.ShardAllocation;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The Redis lock keys of a transaction's balances (04 §2, CG-1) with hot balances locked per shard
 * (jledger 14, D-114): an ordinary balance has its balance key, a hot one the key of the shard the
 * transaction starts on ({@code hash(transaction id) % n}), so postings to different shards do not
 * queue on one lock. The keys are deduplicated and sorted, so every caller acquires them in one
 * order and crossing pairs cannot deadlock. The fallback shard and the all-shards slow path are
 * serialized by Postgres row locks, taken in shard order (Redis is the performance layer; Postgres
 * is the final guard, D-107).
 *
 * <p>Shard counts are cached per tenant and balance: a count never changes once set (V114.1
 * trigger). Ticket 15, which converts balances to hot, must {@link #forget} the converted balance.
 */
@Component
public class HotBalanceLocks {

  static final int MAX_CACHED = 100_000;

  private final BalanceShardRepository shards;
  private final TransactionTemplate readOnly;
  private final Map<String, Optional<Integer>> shardCounts = new ConcurrentHashMap<>();

  public HotBalanceLocks(BalanceShardRepository shards, PlatformTransactionManager transactions) {
    this.shards = shards;
    this.readOnly = new TransactionTemplate(transactions);
    this.readOnly.setReadOnly(true);
  }

  /** The sorted lock keys for a transaction {@code transactionId} between {@code balanceIds}. */
  public java.util.List<String> keys(
      String tenantId, String transactionId, Collection<String> balanceIds) {
    return balanceIds.stream()
        .distinct()
        .map(id -> key(tenantId, transactionId, id))
        .distinct()
        .sorted()
        .toList();
  }

  /** Whether the tenant's balance is hot (cached; see the class comment). */
  public boolean isHot(String tenantId, String balanceId) {
    return shardCount(tenantId, balanceId).isPresent();
  }

  /** Drops the cached shard count of one balance. */
  public void forget(String tenantId, String balanceId) {
    shardCounts.remove(tenantId + "\n" + balanceId);
  }

  private String key(String tenantId, String transactionId, String balanceId) {
    Optional<Integer> count = shardCount(tenantId, balanceId);
    return count.isEmpty()
        ? RedisKeys.balanceLock(tenantId, balanceId)
        : RedisKeys.balanceShardLock(
            tenantId, balanceId, ShardAllocation.startShard(transactionId, count.get()));
  }

  private Optional<Integer> shardCount(String tenantId, String balanceId) {
    String cacheKey = tenantId + "\n" + balanceId;
    Optional<Integer> cached = shardCounts.get(cacheKey);
    if (cached != null) {
      return cached;
    }
    Optional<Integer> loaded =
        Optional.ofNullable(readOnly.execute(s -> shards.shardCount(balanceId)));
    if (shardCounts.size() >= MAX_CACHED) {
      shardCounts.clear();
    }
    shardCounts.put(cacheKey, loaded);
    return loaded;
  }
}
