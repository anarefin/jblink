package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.TransactionEntity;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;

/**
 * The reads behind inflight commit and void (03 §7), as native SQL under RLS: the INFLIGHT legs an
 * action addresses (Blnk {@code GetInflightTransactionsByParentID}, {@code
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

  /** Whether {@code legId} has a VOID child (IF-4). */
  public boolean voided(String legId) {
    Object exists =
        entityManager.createNativeQuery(VOIDED).setParameter("id", legId).getSingleResult();
    return Boolean.TRUE.equals(exists);
  }
}
