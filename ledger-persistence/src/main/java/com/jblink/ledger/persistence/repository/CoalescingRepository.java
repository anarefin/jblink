package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * The native SQL of coalescing (04 §3.5, A-8; Blnk {@code database/transaction_coalescing.go}) and
 * of the hot-pair lane's backlog count (04 §3.6), all under RLS. A QUEUED row is pending until it
 * has a child in APPLIED, INFLIGHT, REJECTED or VOID (its queue copy), as in {@link
 * QueuedAmountsRepository}.
 */
@Repository
public class CoalescingRepository {

  /** The rows a balance update statement carries at most (04 §3.5 step 5). */
  public static final int UPDATE_CHUNK = 1000;

  private static final String PENDING =
      """
      t.status = 'QUEUED'
        AND NOT EXISTS (
          SELECT 1 FROM ledger.transactions child
          WHERE child.parent_transaction = t.transaction_id
            AND child.status IN ('APPLIED', 'REJECTED', 'VOID', 'INFLIGHT'))\
      """;

  /**
   * Siblings a batch may admit: pending, not a split leg or refund ({@code parent_transaction} is
   * null), not atomic, not inflight, not scheduled, in the leader's currency, created after it.
   */
  private static final String ELIGIBLE =
      PENDING
          + """

          AND t.parent_transaction IS NULL AND t.atomic = FALSE AND t.inflight = FALSE
          AND t.scheduled_for IS NULL AND t.currency = :currency
          AND t.transaction_id <> :leader
          AND (t.created_at, t.id) > (CAST(:createdAt AS timestamptz), :leaderRowId)\
          """;

  /** A coalescing scope (04 §3.5 step 2), tried in this order. */
  public enum Scope {
    PAIR("t.source = :source AND t.destination = :destination"),
    SOURCE("t.source = :source"),
    DESTINATION("t.destination = :destination");

    private final String predicate;

    Scope(String predicate) {
      this.predicate = predicate;
    }

    public String tag() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  /** A pending row, as the ordering check sees it. */
  public record PendingRow(String transactionId, String source, Instant createdAt, long rowId) {}

  private final EntityManager entityManager;

  public CoalescingRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Up to {@code limit} siblings of the leader in {@code scope}, in {@code (created_at, id)} order.
   */
  public List<TransactionEntity> siblings(
      Scope scope,
      String source,
      String destination,
      String currency,
      String leaderTransactionId,
      long leaderRowId,
      Instant leaderCreatedAt,
      int limit) {
    String sql =
        "SELECT t.* FROM ledger.transactions t WHERE "
            + scope.predicate
            + " AND "
            + ELIGIBLE
            + " ORDER BY t.created_at, t.id LIMIT :limit";
    Query query =
        entityManager
            .createNativeQuery(sql, TransactionEntity.class)
            .setParameter("currency", currency)
            .setParameter("leader", leaderTransactionId)
            .setParameter("createdAt", leaderCreatedAt)
            .setParameter("leaderRowId", leaderRowId)
            .setParameter("limit", limit);
    if (scope != Scope.DESTINATION) {
      query.setParameter("source", source);
    }
    if (scope != Scope.SOURCE) {
      query.setParameter("destination", destination);
    }
    @SuppressWarnings("unchecked")
    List<TransactionEntity> rows = query.getResultList();
    return rows;
  }

  /**
   * The pending rows of {@code sources} created at or before {@code upTo}, in {@code (created_at,
   * id)} order, at most {@code limit}: what must run before or with a batch's rows (D-4).
   */
  public List<PendingRow> pendingOf(Collection<String> sources, Instant upTo, int limit) {
    if (sources.isEmpty()) {
      return List.of();
    }
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(
                "SELECT t.transaction_id, t.source, t.created_at, t.id FROM ledger.transactions t WHERE t.source IN"
                    + " (:sources) AND t.created_at <= CAST(:upTo AS timestamptz) AND "
                    + PENDING
                    + " ORDER BY t.created_at, t.id LIMIT :limit")
            .setParameter("sources", sources)
            .setParameter("upTo", upTo)
            .setParameter("limit", limit)
            .getResultList();
    List<PendingRow> pending = new ArrayList<>(rows.size());
    for (Object[] row : rows) {
      pending.add(
          new PendingRow(
              (String) row[0], (String) row[1], instant(row[2]), ((Number) row[3]).longValue()));
    }
    return pending;
  }

  private static Instant instant(Object value) {
    if (value instanceof Instant i) {
      return i;
    }
    if (value instanceof java.time.OffsetDateTime o) {
      return o.toInstant();
    }
    if (value instanceof java.sql.Timestamp ts) {
      return ts.toInstant();
    }
    throw new IllegalStateException("unexpected timestamp " + value.getClass());
  }

  /** Which of {@code references} are already stored (04 §3.5 step 8), in one query. */
  public Set<String> existingReferences(Collection<String> references) {
    if (references.isEmpty()) {
      return Set.of();
    }
    @SuppressWarnings("unchecked")
    List<String> found =
        entityManager
            .createNativeQuery(
                "SELECT t.reference FROM ledger.transactions t WHERE t.reference IN (:refs)")
            .setParameter("refs", references)
            .getResultList();
    return new HashSet<>(found);
  }

  /** The balances {@code balanceIds} of the bound tenant, in one query. */
  public List<BalanceEntity> balances(Collection<String> balanceIds) {
    if (balanceIds.isEmpty()) {
      return List.of();
    }
    return entityManager
        .createQuery("SELECT b FROM BalanceEntity b WHERE b.balanceId IN :ids", BalanceEntity.class)
        .setParameter("ids", balanceIds)
        .getResultList();
  }

  /**
   * The pending rows of the pair other than {@code excludedTransactionId}: the hot-pair lane's
   * backlog (04 §3.6).
   */
  public long pendingOnPair(
      String source, String destination, String currency, String excludedTransactionId) {
    Object count =
        entityManager
            .createNativeQuery(
                "SELECT COUNT(*) FROM ledger.transactions t WHERE t.source = :source AND"
                    + " t.destination = :destination AND t.currency = :currency AND"
                    + " t.transaction_id <> :excluded AND "
                    + PENDING)
            .setParameter("source", source)
            .setParameter("destination", destination)
            .setParameter("currency", currency)
            .setParameter("excluded", excludedTransactionId)
            .getSingleResult();
    return ((Number) count).longValue();
  }

  /** New amounts for one balance, written only if its version is still {@code version}. */
  public record BalanceUpdate(
      String balanceId,
      long version,
      BigInteger creditBalance,
      BigInteger debitBalance,
      BigInteger inflightCreditBalance,
      BigInteger inflightDebitBalance,
      @Nullable Long precision) {}

  /**
   * Writes {@code updates} as {@code UPDATE … FROM (VALUES …)} statements of at most {@link
   * #UPDATE_CHUNK} rows, each version-checked, with {@code RETURNING} (04 §3.5 step 5, BAL-4). The
   * derived {@code balance} and {@code inflight_balance} are computed in the statement.
   *
   * @return the balance ids written; fewer than given means a version was stale
   */
  public Set<String> updateBalances(List<BalanceUpdate> updates) {
    Set<String> written = new HashSet<>();
    for (int from = 0; from < updates.size(); from += UPDATE_CHUNK) {
      List<BalanceUpdate> chunk =
          updates.subList(from, Math.min(updates.size(), from + UPDATE_CHUNK));
      StringBuilder values = new StringBuilder();
      for (int i = 0; i < chunk.size(); i++) {
        if (i > 0) {
          values.append(", ");
        }
        values.append(
            String.format(
                "(CAST(:id%1$d AS text), CAST(:v%1$d AS bigint), CAST(:c%1$d AS numeric),"
                    + " CAST(:d%1$d AS numeric), CAST(:ic%1$d AS numeric), CAST(:id_%1$d AS"
                    + " numeric), CAST(:p%1$d AS bigint))",
                i));
      }
      Query query =
          entityManager.createNativeQuery(
              """
              UPDATE ledger.balances b SET
                credit_balance = v.credit,
                debit_balance = v.debit,
                balance = v.credit - v.debit,
                inflight_credit_balance = v.inflight_credit,
                inflight_debit_balance = v.inflight_debit,
                inflight_balance = v.inflight_credit - v.inflight_debit,
                precision = COALESCE(v.precision, b.precision),
                version = b.version + 1
              FROM (VALUES %s) AS v(balance_id, version, credit, debit, inflight_credit,
                inflight_debit, precision)
              WHERE b.balance_id = v.balance_id AND b.version = v.version
              RETURNING b.balance_id
              """
                  .formatted(values));
      for (int i = 0; i < chunk.size(); i++) {
        BalanceUpdate u = chunk.get(i);
        query
            .setParameter("id" + i, u.balanceId())
            .setParameter("v" + i, u.version())
            .setParameter("c" + i, new BigDecimal(u.creditBalance()))
            .setParameter("d" + i, new BigDecimal(u.debitBalance()))
            .setParameter("ic" + i, new BigDecimal(u.inflightCreditBalance()))
            .setParameter("id_" + i, new BigDecimal(u.inflightDebitBalance()))
            .setParameter("p" + i, u.precision());
      }
      @SuppressWarnings("unchecked")
      List<Object> ids = query.getResultList();
      for (Object id : ids) {
        written.add(id.toString());
      }
    }
    return written;
  }
}
