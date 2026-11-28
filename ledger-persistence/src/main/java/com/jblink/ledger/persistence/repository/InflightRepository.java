package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.TransactionEntity;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * The reads behind inflight commit and void (03 §7), as native SQL under RLS: the INFLIGHT legs an
 * action addresses (Jblink {@code GetInflightTransactionsByParentID}, {@code
 * database/transaction_grouping.go:337}), what their children already settled ({@code
 * GetTotalCommittedTransactions}, {@code database/transaction_inflight.go:37}) and whether one was
 * voided ({@code IsParentTransactionVoid}).
 */
@Repository
public class InflightRepository {

  /**
   * The INFLIGHT rows {@code id} names, matched on the server-set {@code parent_transaction} column
   * only (never on client-writable {@code meta_data}): the row itself, its children (the queue copy
   * of a queued hold, the legs of a sync split), and the children of its QUEUED children (the queue
   * copies of a queued split's legs). Oldest first, which is leg order.
   */
  static final String LEGS =
      """
      SELECT * FROM ledger.transactions
      WHERE status = 'INFLIGHT'
        AND (transaction_id = :id
             OR parent_transaction = :id
             OR parent_transaction IN (SELECT q.transaction_id FROM ledger.transactions q
                                       WHERE q.parent_transaction = :id AND q.status = 'QUEUED'))
      ORDER BY created_at, transaction_id
      """;

  static final String COMMITTED =
      """
      SELECT COALESCE(SUM(precise_amount), 0) FROM ledger.transactions
      WHERE parent_transaction = :id AND status = 'APPLIED'
      """;

  static final String VOIDED =
      """
      SELECT EXISTS (SELECT 1 FROM ledger.transactions
                     WHERE parent_transaction = :id AND status = 'VOID')
      """;

  /**
   * INFLIGHT rows with a timer date at or before {@code :dueBy} and no resolving child: no VOID
   * child, and less committed than held (ticket 21; the sweeper's hook, 04 §5).
   */
  static final String OVERDUE_TIMERS =
      """
      SELECT t.transaction_id, t.inflight_expiry_date, t.inflight_commit_date
      FROM ledger.transactions t
      WHERE t.status = 'INFLIGHT'
        AND (t.inflight_expiry_date <= :dueBy OR t.inflight_commit_date <= :dueBy)
        AND NOT EXISTS (SELECT 1 FROM ledger.transactions v
                        WHERE v.parent_transaction = t.transaction_id AND v.status = 'VOID')
        AND t.precise_amount > (SELECT COALESCE(SUM(c.precise_amount), 0) FROM ledger.transactions c
                                WHERE c.parent_transaction = t.transaction_id
                                  AND c.status = 'APPLIED')
      ORDER BY t.created_at, t.transaction_id
      LIMIT :limit
      """;

  /** An unresolved INFLIGHT row with its timer dates ({@link #overdueTimers}). */
  public record TimerRow(
      String transactionId, @Nullable Instant expiryDate, @Nullable Instant commitDate) {}

  private final EntityManager entityManager;

  public InflightRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The INFLIGHT legs {@code id} addresses, possibly none. */
  public List<TransactionEntity> legs(String id) {
    return entityManager
        .unwrap(Session.class)
        .createNativeQuery(LEGS, TransactionEntity.class)
        .setParameter("id", id)
        .getResultList();
  }

  /** Σ {@code precise_amount} of the APPLIED children of {@code legId} (IF-2). */
  public BigInteger committed(String legId) {
    Object sum =
        entityManager.createNativeQuery(COMMITTED).setParameter("id", legId).getSingleResult();
    if (sum instanceof BigDecimal d) {
      return d.toBigIntegerExact();
    }
    return sum instanceof BigInteger i
        ? i
        : new BigDecimal(String.valueOf(sum)).toBigIntegerExact();
  }

  /** Up to {@code limit} unresolved INFLIGHT rows with a timer date at or before {@code dueBy}. */
  public List<TimerRow> overdueTimers(Instant dueBy, int limit) {
    List<?> rows =
        entityManager
            .createNativeQuery(OVERDUE_TIMERS)
            .setParameter("dueBy", OffsetDateTime.ofInstant(dueBy, ZoneOffset.UTC))
            .setParameter("limit", limit)
            .getResultList();
    return rows.stream()
        .map(r -> (Object[]) r)
        .map(r -> new TimerRow((String) r[0], instant(r[1]), instant(r[2])))
        .toList();
  }

  private static @Nullable Instant instant(@Nullable Object value) {
    return switch (value) {
      case null -> null;
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case java.sql.Timestamp ts -> ts.toInstant();
      default -> throw new IllegalStateException("unexpected timestamp " + value.getClass());
    };
  }

  /** Whether {@code legId} has a VOID child (IF-4). */
  public boolean voided(String legId) {
    Object exists =
        entityManager.createNativeQuery(VOIDED).setParameter("id", legId).getSingleResult();
    return Boolean.TRUE.equals(exists);
  }
}
