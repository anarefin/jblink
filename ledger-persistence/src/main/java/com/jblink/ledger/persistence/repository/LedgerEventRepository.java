package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ledger.ledger_events} (jledger 10, V110.1, D-110.1), as native SQL under RLS: the bound
 * tenant's events only. Writes go through {@link #lockCounter}, {@link #claimKey}, {@link #insert}
 * and {@link #saveCounter}, all in the database transaction of the change the events report.
 */
@Repository
public class LedgerEventRepository {

  /** One stored event; {@code payload} is the stored JSON object, decoded. */
  public record Row(
      long seq,
      UUID eventId,
      String type,
      String aggregateType,
      String aggregateId,
      Map<String, Object> payload,
      Instant occurredAt) {}

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  static final String LOCK_COUNTER =
      """
      INSERT INTO ledger.ledger_event_counters (tenant_id, last_seq)
      VALUES (current_setting('app.tenant_id', true), 0)
      ON CONFLICT (tenant_id) DO UPDATE SET last_seq = ledger.ledger_event_counters.last_seq
      RETURNING last_seq
      """;

  /** Only the bound tenant's row, named explicitly rather than left to RLS alone. */
  static final String SAVE_COUNTER =
      """
      UPDATE ledger.ledger_event_counters SET last_seq = :seq
      WHERE tenant_id = current_setting('app.tenant_id', true)
      """;

  static final String PAGE =
      """
      SELECT seq, event_id, type, aggregate_type, aggregate_id, CAST(payload AS text), occurred_at
      FROM ledger.ledger_events
      WHERE seq > :after AND (CAST(:type AS text) IS NULL OR type = CAST(:type AS text))
      ORDER BY seq
      LIMIT :limit
      """;

  private final EntityManager entityManager;

  public LedgerEventRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Locks the bound tenant's counter row (creating it at 0) until the transaction ends, and returns
   * the last seq used.
   */
  public long lockCounter() {
    return ((Number) entityManager.createNativeQuery(LOCK_COUNTER).getSingleResult()).longValue();
  }

  /**
   * Records {@code dedupKey} with {@code seq}.
   *
   * @return {@code false} if the key was already recorded: the event was written before
   */
  public boolean claimKey(String dedupKey, long seq) {
    return entityManager
            .createNativeQuery(
                "INSERT INTO ledger.ledger_event_keys (dedup_key, seq) VALUES (:key, :seq)"
                    + " ON CONFLICT (tenant_id, dedup_key) DO NOTHING")
            .setParameter("key", dedupKey)
            .setParameter("seq", seq)
            .executeUpdate()
        == 1;
  }

  /** Appends one event of the bound tenant. */
  public void insert(
      UUID eventId,
      long seq,
      String type,
      String aggregateType,
      String aggregateId,
      Map<String, Object> payload) {
    entityManager
        .createNativeQuery(
            "INSERT INTO ledger.ledger_events"
                + " (event_id, tenant_id, seq, type, aggregate_type, aggregate_id, payload)"
                + " VALUES (:eventId, current_setting('app.tenant_id', true), :seq, :type,"
                + " :aggregateType, :aggregateId, CAST(:payload AS jsonb))")
        .setParameter("eventId", eventId)
        .setParameter("seq", seq)
        .setParameter("type", type)
        .setParameter("aggregateType", aggregateType)
        .setParameter("aggregateId", aggregateId)
        .setParameter("payload", JSON.writeValueAsString(payload))
        .executeUpdate();
  }

  /** Stores the last seq used; the row is locked by {@link #lockCounter}. */
  public void saveCounter(long lastSeq) {
    int updated =
        entityManager.createNativeQuery(SAVE_COUNTER).setParameter("seq", lastSeq).executeUpdate();
    if (updated != 1) {
      throw new IllegalStateException(
          "expected to update the bound tenant's event counter, updated " + updated + " rows");
    }
  }

  /** Up to {@code limit} events after {@code after}, in seq order, of {@code type} if given. */
  public List<Row> page(long after, int limit, @Nullable String type) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(PAGE)
            .setParameter("after", after)
            .setParameter("type", type)
            .setParameter("limit", limit)
            .getResultList();
    List<Row> result = new ArrayList<>(rows.size());
    for (Object[] r : rows) {
      result.add(
          new Row(
              ((Number) r[0]).longValue(),
              (UUID) r[1],
              (String) r[2],
              (String) r[3],
              (String) r[4],
              decode((String) r[5]),
              instant(r[6])));
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> decode(String json) {
    return JSON.readValue(json, Map.class);
  }

  private static Instant instant(Object value) {
    return switch (value) {
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case java.sql.Timestamp t -> t.toInstant();
      default -> throw new IllegalStateException("unexpected occurred_at type " + value.getClass());
    };
  }
}
