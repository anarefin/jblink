package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.TransactionEntity;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Queued work Redis may have lost (04 §5, §6, §7; 07 §3), read under RLS for the bound tenant:
 *
 * <ul>
 *   <li>stuck QUEUED parents with no child, oldest first (port of Blnk {@code
 *       database/transaction_recovery.go GetStuckQueuedTransactions});
 *   <li>overdue SCHEDULED parents with no child, for the sweeper;
 *   <li>the tenant's QUEUED rows with no child, counted up to a cap (the enqueue quota);
 *   <li>a metadata-only merge on one row, which the immutability trigger allows (TXN-1).
 * </ul>
 *
 * Cut-offs come from the caller's clock (10 §3), not the database's.
 */
@Repository
public class QueueRecoveryRepository {

  private static final String NO_CHILD =
      """
      NOT EXISTS (
          SELECT 1 FROM ledger.transactions child
          WHERE child.parent_transaction = t.transaction_id)\
      """;

  static final String STUCK_QUEUED =
      """
      SELECT t.* FROM ledger.transactions t
      WHERE t.status = 'QUEUED' AND t.created_at < :cutoff AND %s
      ORDER BY t.created_at, t.id LIMIT :limit\
      """
          .formatted(NO_CHILD);

  static final String OVERDUE_SCHEDULED =
      """
      SELECT t.* FROM ledger.transactions t
      WHERE t.status = 'SCHEDULED' AND t.scheduled_for < :cutoff AND %s
      ORDER BY t.scheduled_for, t.id LIMIT :limit\
      """
          .formatted(NO_CHILD);

  static final String PENDING_QUEUED =
      """
      SELECT count(*) FROM (
          SELECT 1 FROM ledger.transactions t WHERE t.status = 'QUEUED' AND %s LIMIT :cap) p\
      """
          .formatted(NO_CHILD);

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final EntityManager entityManager;

  public QueueRecoveryRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Up to {@code limit} QUEUED rows created before {@code cutoff} with no child, oldest first. */
  public List<TransactionEntity> findStuckQueued(Instant cutoff, int limit) {
    return rows(STUCK_QUEUED, cutoff, limit);
  }

  /**
   * Up to {@code limit} SCHEDULED rows whose {@code scheduled_for} is before {@code cutoff} and
   * that have no child, earliest first.
   */
  public List<TransactionEntity> findOverdueScheduled(Instant cutoff, int limit) {
    return rows(OVERDUE_SCHEDULED, cutoff, limit);
  }

  /** The tenant's QUEUED rows with no child, counting no further than {@code cap}. */
  public long countPendingQueued(int cap) {
    return ((Number)
            entityManager
                .createNativeQuery(PENDING_QUEUED)
                .setParameter("cap", cap)
                .getSingleResult())
        .longValue();
  }

  /**
   * Merges {@code patch} into the {@code meta_data} of {@code transactionId} only (not its
   * children). Returns the rows changed, 0 or 1.
   */
  public int mergeMetadata(String transactionId, Map<String, Object> patch) {
    return entityManager
        .createNativeQuery(
            "UPDATE ledger.transactions SET meta_data = (CASE WHEN jsonb_typeof(meta_data) ="
                + " 'object' THEN meta_data ELSE CAST('{}' AS jsonb) END) || CAST(:patch AS"
                + " jsonb) WHERE transaction_id = :id")
        .setParameter("patch", JSON.writeValueAsString(patch))
        .setParameter("id", transactionId)
        .executeUpdate();
  }

  @SuppressWarnings("unchecked")
  private List<TransactionEntity> rows(String sql, Instant cutoff, int limit) {
    return entityManager
        .createNativeQuery(sql, TransactionEntity.class)
        .setParameter("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .setParameter("limit", limit)
        .getResultList();
  }
}
