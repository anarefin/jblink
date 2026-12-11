package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * Balance snapshots and the historical replay (03 §12, 02 §2.9; Jblink {@code database/balance.go}
 * {@code TakeBalanceSnapshots:1524}, {@code getMostRecentSnapshot:1578}, {@code
 * GetBalanceAtTime:1766}), native SQL under RLS. The apply sequence is {@code transactions.id}.
 */
@Repository
public class BalanceSnapshotRepository {

  /**
   * One batch of balances after {@code :after} (by {@code balances.id}), each with its latest
   * APPLIED row (one indexed probe per side), inserted at {@code :now}. An ad hoc snapshot ({@code
   * :businessDate} null) is skipped when the balance already has one that UTC day ({@code
   * uq_snapshot_balance_day}); an EOD snapshot when it already has one for that business date
   * ({@code uq_snapshot_balance_business_date}, jledger 17).
   */
  static final String TAKE_BATCH =
      """
      WITH batch AS (
        SELECT b.* FROM ledger.balances_aggregate b WHERE b.id > :after ORDER BY b.id LIMIT :limit
      ),
      written AS (
        INSERT INTO ledger.balance_snapshots
          (tenant_id, balance_id, ledger_id, balance, credit_balance, debit_balance,
           inflight_balance, inflight_credit_balance, inflight_debit_balance, currency,
           snapshot_time, last_tx_id, last_tx_seq, business_date)
        SELECT b.tenant_id, b.balance_id, b.ledger_id, b.balance, b.credit_balance,
               b.debit_balance, b.inflight_balance, b.inflight_credit_balance,
               b.inflight_debit_balance, b.currency, :now, last.transaction_id, last.id,
               CAST(:businessDate AS date)
        FROM batch b
        LEFT JOIN LATERAL (
          SELECT x.id, x.transaction_id FROM (
            (SELECT t.id, t.transaction_id FROM ledger.transactions t
             WHERE t.source = b.balance_id AND t.status = 'APPLIED' ORDER BY t.id DESC LIMIT 1)
            UNION ALL
            (SELECT t.id, t.transaction_id FROM ledger.transactions t
             WHERE t.destination = b.balance_id AND t.status = 'APPLIED'
             ORDER BY t.id DESC LIMIT 1)
          ) x ORDER BY x.id DESC LIMIT 1
        ) last ON TRUE
        ON CONFLICT DO NOTHING
        RETURNING 1
      )
      SELECT (SELECT count(*) FROM batch), (SELECT max(id) FROM batch),
             (SELECT count(*) FROM written)
      """;

  static final String LATEST_USABLE =
      """
      SELECT CAST(credit_balance AS text), CAST(debit_balance AS text), last_tx_seq
      FROM ledger.balance_snapshots
      WHERE balance_id = :balanceId AND snapshot_time <= :at AND last_tx_seq IS NOT NULL
      ORDER BY snapshot_time DESC LIMIT 1
      """;

  /**
   * 03 §12 step 2, aggregated in SQL: rows after the start sequence that are effective by {@code
   * :at} are added, rows up to it that are effective after {@code :at} are subtracted; a row moves
   * the debit side when the balance is its source and the credit side when it is its destination.
   */
  static final String REPLAY =
      """
      SELECT
        CAST(COALESCE(SUM(CASE WHEN source = :balanceId
              THEN CASE WHEN id <= :seq THEN -precise_amount ELSE precise_amount END END), 0)
             AS text),
        CAST(COALESCE(SUM(CASE WHEN destination = :balanceId
              THEN CASE WHEN id <= :seq THEN -precise_amount ELSE precise_amount END END), 0)
             AS text)
      FROM ledger.transactions
      WHERE (source = :balanceId OR destination = :balanceId) AND status = 'APPLIED'
        AND ((id > :seq AND effective_date <= :at) OR (id <= :seq AND effective_date > :at))
      """;

  /** The outcome of one batch: balances read, the last balance row id, snapshots written. */
  public record Batch(int balances, long lastId, int written) {}

  /** A usable start point: the snapshot's credit and debit sums and its apply sequence. */
  public record StartPoint(BigInteger creditBalance, BigInteger debitBalance, long lastTxSeq) {}

  /** Signed sums to add to the start point. */
  public record Delta(BigInteger credit, BigInteger debit) {}

  private final EntityManager entityManager;

  public BalanceSnapshotRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Ad hoc snapshots of up to {@code limit} balances with a row id above {@code afterId}. */
  public Batch takeBatch(long afterId, int limit, Instant now) {
    return takeBatch(afterId, limit, now, null);
  }

  /**
   * Snapshots up to {@code limit} balances with a row id above {@code afterId}, at {@code now},
   * stamped with {@code businessDate} (an EOD run, jledger 17) or with none (ad hoc).
   */
  public Batch takeBatch(long afterId, int limit, Instant now, @Nullable LocalDate businessDate) {
    Object[] row =
        (Object[])
            entityManager
                .createNativeQuery(TAKE_BATCH)
                .setParameter("after", afterId)
                .setParameter("limit", limit)
                .setParameter("now", Timestamp.from(now))
                .setParameter("businessDate", businessDate == null ? null : businessDate.toString())
                .getSingleResult();
    return new Batch(
        ((Number) row[0]).intValue(),
        row[1] == null ? afterId : ((Number) row[1]).longValue(),
        ((Number) row[2]).intValue());
  }

  /** The latest snapshot at or before {@code at} that has a {@code last_tx_seq}. */
  public Optional<StartPoint> latestUsable(String balanceId, Instant at) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(LATEST_USABLE)
            .setParameter("balanceId", balanceId)
            .setParameter("at", Timestamp.from(at))
            .getResultList();
    return rows.stream()
        .findFirst()
        .map(r ->
            new StartPoint(
                new BigInteger((String) r[0]),
                new BigInteger((String) r[1]),
                ((Number) r[2]).longValue()));
  }

  /** The signed replay from {@code seq} (0 = from source) to {@code at}. */
  public Delta replay(String balanceId, long seq, Instant at) {
    Object[] row =
        (Object[])
            entityManager
                .createNativeQuery(REPLAY)
                .setParameter("balanceId", balanceId)
                .setParameter("seq", seq)
                .setParameter("at", Timestamp.from(at))
                .getSingleResult();
    return new Delta(new BigInteger(text(row[1])), new BigInteger(text(row[0])));
  }

  private static String text(@Nullable Object value) {
    return value == null ? "0" : value.toString();
  }
}
