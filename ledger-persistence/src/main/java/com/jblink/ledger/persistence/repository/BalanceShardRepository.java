package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * The shard rows of hot balances (jledger 14, Q12, D-114), native SQL under RLS. Shards are created
 * by the {@code balances_create_shards} trigger and never exposed to callers; the {@code
 * balance_shards_guard_floor} trigger keeps the aggregate above the floor declared through {@link
 * BalanceWriteRepository#declareFloors}.
 *
 * <p>Locking: {@link #tryApply} runs inside a savepoint and rolls it back when the shard cannot
 * take the change, because Postgres keeps the row lock of a row it locked and then rejected on
 * re-check (a concurrent writer had just changed it). So a refused try keeps no shard lock, and
 * {@link #lockAll} locks every shard in shard order. A writer that tries one shard, then another,
 * then locks all, never waits while holding a shard of the same balance, and two writers cannot
 * deadlock on one balance's shards.
 */
@Repository
public class BalanceShardRepository {

  /** One shard's component sums: a plain value, so reading it touches no table. */
  @TouchesNoTenantTable
  public record ShardRow(
      int shardNo,
      BigInteger creditBalance,
      BigInteger debitBalance,
      BigInteger inflightCreditBalance,
      BigInteger inflightDebitBalance,
      long version) {}

  static final String TRY_APPLY =
      """
      UPDATE ledger.balance_shards SET
        credit_balance = credit_balance + CAST(:dc AS numeric),
        debit_balance = debit_balance + CAST(:dd AS numeric),
        balance = balance + CAST(:dc AS numeric) - CAST(:dd AS numeric),
        inflight_credit_balance = inflight_credit_balance + CAST(:dic AS numeric),
        inflight_debit_balance = inflight_debit_balance + CAST(:did AS numeric),
        inflight_balance = inflight_balance + CAST(:dic AS numeric) - CAST(:did AS numeric),
        version = version + 1
      WHERE balance_id = :balanceId AND shard_no = :shardNo
        AND inflight_credit_balance + CAST(:dic AS numeric) >= 0
        AND inflight_debit_balance + CAST(:did AS numeric) >= 0
        AND (CAST(:dc AS numeric) - CAST(:dd AS numeric) - CAST(:did AS numeric) >= 0
          OR balance + CAST(:dc AS numeric) - CAST(:dd AS numeric)
             - inflight_debit_balance - CAST(:did AS numeric) >= 0)
      """;

  static final String LOCK_ALL =
      """
      SELECT shard_no, CAST(credit_balance AS text), CAST(debit_balance AS text),
             CAST(inflight_credit_balance AS text), CAST(inflight_debit_balance AS text), version
      FROM ledger.balance_shards WHERE balance_id = :balanceId ORDER BY shard_no FOR UPDATE
      """;

  static final String WRITE =
      """
      UPDATE ledger.balance_shards SET
        credit_balance = :credit,
        debit_balance = :debit,
        balance = CAST(:credit AS numeric) - CAST(:debit AS numeric),
        inflight_credit_balance = :inflightCredit,
        inflight_debit_balance = :inflightDebit,
        inflight_balance = CAST(:inflightCredit AS numeric) - CAST(:inflightDebit AS numeric),
        version = version + 1
      WHERE balance_id = :balanceId AND shard_no = :shardNo AND version = :version
      """;

  static final String FIX_PRECISION =
      """
      UPDATE ledger.balances SET precision = COALESCE(precision, :precision)
      WHERE balance_id = :balanceId RETURNING precision
      """;

  private final EntityManager entityManager;

  public BalanceShardRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The balance's shard count, or {@code null} when it is not hot (or not the tenant's). */
  public @Nullable Integer shardCount(String balanceId) {
    List<?> rows =
        entityManager
            .createNativeQuery(
                "SELECT shard_count FROM ledger.balances WHERE balance_id = :balanceId")
            .setParameter("balanceId", balanceId)
            .getResultList();
    return rows.isEmpty() || rows.get(0) == null ? null : ((Number) rows.get(0)).intValue();
  }

  /**
   * Adds the signed change to one shard if, afterwards, its inflight sums are not negative and,
   * when the change lowers available, its available is not negative (the fast path).
   *
   * @return 1 when written (the shard is then locked until commit), 0 when the shard cannot take it
   */
  public int tryApply(
      String balanceId,
      int shardNo,
      BigInteger credit,
      BigInteger debit,
      BigInteger inflightCredit,
      BigInteger inflightDebit) {
    entityManager.createNativeQuery("SAVEPOINT jblink_shard_try").executeUpdate();
    int rows =
        entityManager
            .createNativeQuery(TRY_APPLY)
            .setParameter("dc", new BigDecimal(credit))
            .setParameter("dd", new BigDecimal(debit))
            .setParameter("dic", new BigDecimal(inflightCredit))
            .setParameter("did", new BigDecimal(inflightDebit))
            .setParameter("balanceId", balanceId)
            .setParameter("shardNo", shardNo)
            .executeUpdate();
    entityManager
        .createNativeQuery(
            rows == 1
                ? "RELEASE SAVEPOINT jblink_shard_try"
                : "ROLLBACK TO SAVEPOINT jblink_shard_try")
        .executeUpdate();
    return rows;
  }

  /** Locks every shard of the balance in shard order and returns them (the slow path). */
  public List<ShardRow> lockAll(String balanceId) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(LOCK_ALL)
            .setParameter("balanceId", balanceId)
            .getResultList();
    List<ShardRow> result = new ArrayList<>(rows.size());
    for (Object[] r : rows) {
      result.add(
          new ShardRow(
              ((Number) r[0]).intValue(),
              new BigInteger(r[1].toString()),
              new BigInteger(r[2].toString()),
              new BigInteger(r[3].toString()),
              new BigInteger(r[4].toString()),
              ((Number) r[5]).longValue()));
    }
    return result;
  }

  /**
   * Sets one locked shard's component sums if its version is still {@code expectedVersion}.
   *
   * @return 1, or 0 when the shard changed since {@link #lockAll} read it
   */
  public int write(
      String balanceId,
      int shardNo,
      long expectedVersion,
      BigInteger credit,
      BigInteger debit,
      BigInteger inflightCredit,
      BigInteger inflightDebit) {
    return entityManager
        .createNativeQuery(WRITE)
        .setParameter("credit", new BigDecimal(credit))
        .setParameter("debit", new BigDecimal(debit))
        .setParameter("inflightCredit", new BigDecimal(inflightCredit))
        .setParameter("inflightDebit", new BigDecimal(inflightDebit))
        .setParameter("balanceId", balanceId)
        .setParameter("shardNo", shardNo)
        .setParameter("version", expectedVersion)
        .executeUpdate();
  }

  /**
   * Fixes a hot balance's precision on its first transaction (D-15) without touching its amounts.
   *
   * @return the precision now stored, which differs from {@code precision} when a concurrent first
   *     transaction fixed another one
   */
  public long fixPrecision(String balanceId, long precision) {
    Object stored =
        entityManager
            .createNativeQuery(FIX_PRECISION)
            .setParameter("precision", precision)
            .setParameter("balanceId", balanceId)
            .getSingleResult();
    return ((Number) stored).longValue();
  }
}
