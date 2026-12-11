package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * Jledger 15 (Q12, D-115.1, D-115.2): converting a balance to hot and the rebalancer's reads,
 * native SQL under RLS. Shard writes go through {@link BalanceShardRepository}.
 */
@Repository
public class HotBalanceMaintenanceRepository {

  /** A balance locked for conversion: its shard count (null when ordinary) and inflight sums. */
  public record ConversionTarget(
      @Nullable Integer shardCount, BigInteger inflightCredit, BigInteger inflightDebit) {}

  /** What a rebalance transfer needs of a hot balance. */
  public record HotBalance(
      String balanceId, int shardCount, String currency, @Nullable Long precision) {}

  static final String LOCK_FOR_CONVERSION =
      """
      SELECT shard_count, CAST(inflight_credit_balance AS text),
             CAST(inflight_debit_balance AS text)
      FROM ledger.balances WHERE balance_id = :balanceId FOR UPDATE
      """;

  /**
   * The row's amounts move into the shards in the same statement: the {@code
   * balances_create_shards} trigger (V115.1) gives the new shards the row's old amounts.
   */
  static final String CONVERT =
      """
      UPDATE ledger.balances SET shard_count = :shardCount,
        balance = 0, credit_balance = 0, debit_balance = 0,
        inflight_balance = 0, inflight_credit_balance = 0, inflight_debit_balance = 0,
        version = version + 1
      WHERE balance_id = :balanceId AND shard_count IS NULL
      """;

  static final String HOT_BALANCES =
      """
      SELECT balance_id, shard_count, currency, precision FROM ledger.balances
      WHERE shard_count IS NOT NULL AND balance_id > :after
      ORDER BY balance_id LIMIT :limit
      """;

  static final String SHARD_AVAILABLE =
      """
      SELECT CAST(balance - inflight_debit_balance AS text) FROM ledger.balance_shards
      WHERE balance_id = :balanceId ORDER BY shard_no
      """;

  private final EntityManager entityManager;

  public HotBalanceMaintenanceRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Locks the balance row for conversion, or {@code null} when there is no such balance. */
  public @Nullable ConversionTarget lockForConversion(String balanceId) {
    List<?> rows =
        entityManager
            .createNativeQuery(LOCK_FOR_CONVERSION)
            .setParameter("balanceId", balanceId)
            .getResultList();
    if (rows.isEmpty()) {
      return null;
    }
    Object[] r = (Object[]) rows.getFirst();
    return new ConversionTarget(
        r[0] == null ? null : ((Number) r[0]).intValue(),
        new BigInteger(r[1].toString()),
        new BigInteger(r[2].toString()));
  }

  /**
   * Makes the balance hot with {@code shardCount} shards and moves its amounts into them.
   *
   * @return 1, or 0 when the balance is already hot
   */
  public int convert(String balanceId, int shardCount) {
    return entityManager
        .createNativeQuery(CONVERT)
        .setParameter("shardCount", shardCount)
        .setParameter("balanceId", balanceId)
        .executeUpdate();
  }

  /** Up to {@code limit} hot balances of the bound tenant with an id after {@code after}. */
  public List<HotBalance> hotBalances(String after, int limit) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(HOT_BALANCES)
            .setParameter("after", after)
            .setParameter("limit", limit)
            .getResultList();
    List<HotBalance> result = new ArrayList<>(rows.size());
    for (Object[] r : rows) {
      result.add(
          new HotBalance(
              (String) r[0],
              ((Number) r[1]).intValue(),
              (String) r[2],
              r[3] == null ? null : ((Number) r[3]).longValue()));
    }
    return result;
  }

  /** Each shard's available amount ({@code balance - inflight_debit_balance}), unlocked. */
  public List<BigInteger> shardAvailable(String balanceId) {
    List<?> rows =
        entityManager
            .createNativeQuery(SHARD_AVAILABLE)
            .setParameter("balanceId", balanceId)
            .getResultList();
    return rows.stream().map(r -> new BigInteger(r.toString())).toList();
  }
}
