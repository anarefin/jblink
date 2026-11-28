package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes outbox events (02 §2.15, 04 §3.2) as {@code ledger_app}, in the caller's database
 * transaction, so an event commits or rolls back with the ledger change that caused it (D-2). The
 * tenant comes from {@code app.tenant_id} (the column default), and RLS checks it.
 */
@Repository
public class OutboxEventRepository {

  static final String INSERT =
      """
      INSERT INTO ledger.outbox_events
        (event_type, aggregate_type, aggregate_id, dedup_key, payload, max_attempts)
      VALUES (:eventType, :aggregateType, :aggregateId, CAST(:dedupKey AS text), CAST(:payload AS jsonb),
        :maxAttempts)
      RETURNING id
      """;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final EntityManager entityManager;

  public OutboxEventRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Inserts a {@code pending} event, due now; returns its id. */
  public long insert(
      String eventType,
      String aggregateType,
      String aggregateId,
      @Nullable String dedupKey,
      Map<String, Object> payload,
      int maxAttempts) {
    Object id =
        entityManager
            .createNativeQuery(INSERT)
            .setParameter("eventType", eventType)
            .setParameter("aggregateType", aggregateType)
            .setParameter("aggregateId", aggregateId)
            .setParameter("dedupKey", dedupKey)
            .setParameter("payload", JSON.writeValueAsString(payload))
            .setParameter("maxAttempts", maxAttempts)
            .getSingleResult();
    return ((Number) id).longValue();
  }

  static final String INSERT_UNLESS_PENDING =
      """
      INSERT INTO ledger.outbox_events
        (event_type, aggregate_type, aggregate_id, dedup_key, payload, max_attempts)
      VALUES (:eventType, :aggregateType, :aggregateId, :dedupKey, CAST(:payload AS jsonb),
        :maxAttempts)
      ON CONFLICT (tenant_id, event_type, dedup_key)
        WHERE dedup_key IS NOT NULL AND status <> 'completed'
        DO NOTHING
      RETURNING id
      """;

  /**
   * Inserts a {@code pending} event unless an undelivered event of this tenant and type already has
   * {@code dedupKey}; returns its id, or {@code null} when the existing event covers it.
   */
  public @Nullable Long insertUnlessPending(
      String eventType,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload,
      int maxAttempts) {
    java.util.List<?> ids =
        entityManager
            .createNativeQuery(INSERT_UNLESS_PENDING)
            .setParameter("eventType", eventType)
            .setParameter("aggregateType", aggregateType)
            .setParameter("aggregateId", aggregateId)
            .setParameter("dedupKey", dedupKey)
            .setParameter("payload", JSON.writeValueAsString(payload))
            .setParameter("maxAttempts", maxAttempts)
            .getResultList();
    return ids.isEmpty() ? null : ((Number) ids.getFirst()).longValue();
  }
}
