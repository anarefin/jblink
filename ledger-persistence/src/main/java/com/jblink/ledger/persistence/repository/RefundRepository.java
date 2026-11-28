package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.util.Collection;
import java.util.List;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;

/**
 * The reads behind refunds (03 §8), as native SQL under RLS, matched on the server-set {@code
 * parent_transaction} column only, never on client-writable {@code meta_data}: the legs of a parent
 * (Jblink {@code GetRefundableTransactionsByParentID}) and whether a transaction already has its
 * refund (Jblink {@code IsTransactionRefunded}).
 */
@Repository
public class RefundRepository {

  /** The children of {@code id} other than its own refund rows, oldest first (leg order). */
  static final String LEGS =
      """
      SELECT transaction_id FROM ledger.transactions
      WHERE parent_transaction = :id AND reference <> :id || '_refund'
      ORDER BY created_at, transaction_id
      """;

  /** A child of one of {@code ids} that moves {@code src} to {@code dst}: a refund (Jblink). */
  static final String REFUNDED =
      """
      SELECT EXISTS (SELECT 1 FROM ledger.transactions
                     WHERE parent_transaction IN (:ids)
                       AND source = :src AND destination = :dst)
      """;

  private final EntityManager entityManager;

  public RefundRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The ids of the legs {@code parentId} has, possibly none. */
  public List<String> legs(String parentId) {
    return entityManager
        .unwrap(Session.class)
        .createNativeQuery(LEGS, String.class)
        .setParameter("id", parentId)
        .getResultList();
  }

  /**
   * Whether a child of one of {@code parentIds} moves {@code source} to {@code destination}.
   *
   * @param source the refund's source, the original's destination
   */
  public boolean refunded(Collection<String> parentIds, String source, String destination) {
    Object exists =
        entityManager
            .createNativeQuery(REFUNDED)
            .setParameter("ids", parentIds)
            .setParameter("src", source)
            .setParameter("dst", destination)
            .getSingleResult();
    return Boolean.TRUE.equals(exists);
  }
}
