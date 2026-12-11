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

  /**
   * One batch of EOD snapshots as of {@code :cutoff}, the end of the business date (jledger 17):
   * balances created before the cutoff, each read from {@code balances_aggregate} (a hot balance is
   * its row plus its shards) minus the moves of its rows created at or after the cutoff, by the
   * same rules as the self-reconciliation ({@link SelfReconRepository}): credit and debit from
   * APPLIED rows, inflight credit and debit from INFLIGHT rows minus their APPLIED and VOID
   * children. Rows are cut by {@code created_at}, as the export cuts a business date's
   * transactions, so the EOD snapshots of D-1 and D differ by exactly D's exported postings. The
   * last applied row is the latest one before the cutoff.
   */
  static final String TAKE_BATCH_AS_OF =
      """
      WITH batch AS (
        SELECT b.* FROM ledger.balances_aggregate b
        WHERE b.id > :after AND b.created_at < :cutoff ORDER BY b.id LIMIT :limit
      ),
      written AS (
        INSERT INTO ledger.balance_snapshots
          (tenant_id, balance_id, ledger_id, balance, credit_balance, debit_balance,
           inflight_balance, inflight_credit_balance, inflight_debit_balance, currency,
           snapshot_time, last_tx_id, last_tx_seq, business_date)
        SELECT b.tenant_id, b.balance_id, b.ledger_id,
               b.balance - (later.credit - later.debit),
               b.credit_balance - later.credit,
               b.debit_balance - later.debit,
               b.inflight_balance - (later.inflight_credit - later.inflight_debit),
               b.inflight_credit_balance - later.inflight_credit,
               b.inflight_debit_balance - later.inflight_debit,
               b.currency, :cutoff, last.transaction_id, last.id, CAST(:businessDate AS date)
        FROM batch b
        CROSS JOIN LATERAL (
          SELECT COALESCE(sum(m.credit), 0) AS credit, COALESCE(sum(m.debit), 0) AS debit,
                 COALESCE(sum(m.inflight_credit), 0) AS inflight_credit,
                 COALESCE(sum(m.inflight_debit), 0) AS inflight_debit
          FROM (
            SELECT
              CASE WHEN t.status = 'APPLIED' THEN t.precise_amount ELSE 0 END AS credit,
              0 AS debit,
              CASE WHEN t.status = 'INFLIGHT' THEN t.precise_amount
                   WHEN t.status IN ('APPLIED', 'VOID') AND t.parent_transaction IS NOT NULL
                     AND EXISTS (SELECT 1 FROM ledger.transactions p
                                 WHERE p.transaction_id = t.parent_transaction
                                   AND p.status = 'INFLIGHT')
                   THEN -t.precise_amount ELSE 0 END AS inflight_credit,
              0 AS inflight_debit
            FROM ledger.transactions t
            WHERE t.destination = b.balance_id AND t.source IS NOT NULL
              AND t.created_at >= :cutoff AND t.status IN ('APPLIED', 'INFLIGHT', 'VOID')
            UNION ALL
            SELECT
              0,
              CASE WHEN t.status = 'APPLIED' THEN t.precise_amount ELSE 0 END,
              0,
              CASE WHEN t.status = 'INFLIGHT' THEN t.precise_amount
                   WHEN t.status IN ('APPLIED', 'VOID') AND t.parent_transaction IS NOT NULL
                     AND EXISTS (SELECT 1 FROM ledger.transactions p
                                 WHERE p.transaction_id = t.parent_transaction
                                   AND p.status = 'INFLIGHT')
                   THEN -t.precise_amount ELSE 0 END
            FROM ledger.transactions t
            WHERE t.source = b.balance_id AND t.destination IS NOT NULL
              AND t.created_at >= :cutoff AND t.status IN ('APPLIED', 'INFLIGHT', 'VOID')
          ) m
        ) later
        LEFT JOIN LATERAL (
          SELECT x.id, x.transaction_id FROM (
            (SELECT t.id, t.transaction_id FROM ledger.transactions t
             WHERE t.source = b.balance_id AND t.status = 'APPLIED' AND t.created_at < :cutoff
             ORDER BY t.id DESC LIMIT 1)
            UNION ALL
            (SELECT t.id, t.transaction_id FROM ledger.transactions t
             WHERE t.destination = b.balance_id AND t.status = 'APPLIED'
               AND t.created_at < :cutoff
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
    return batch(row, afterId);
  }

  /**
   * EOD snapshots of {@code businessDate} for up to {@code limit} balances with a row id above
   * {@code afterId}, each as of {@code cutoff} (the end of the business date; {@link
   * #TAKE_BATCH_AS_OF}).
   */
  public Batch takeBatchAsOf(long afterId, int limit, Instant cutoff, LocalDate businessDate) {
    Object[] row =
        (Object[])
            entityManager
                .createNativeQuery(TAKE_BATCH_AS_OF)
                .setParameter("after", afterId)
                .setParameter("limit", limit)
                .setParameter("cutoff", Timestamp.from(cutoff))
                .setParameter("businessDate", businessDate.toString())
                .getSingleResult();
    return batch(row, afterId);
  }

  private static Batch batch(Object[] row, long afterId) {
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
