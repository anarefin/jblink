package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads of {@code ledger.metadata_history} (jledger 06, V106.2), as native SQL under RLS: rows of
 * other tenants, and their entities, are invisible. The rows are written only by the database
 * trigger on {@code meta_data} changes.
 */
@Repository
public class MetadataHistoryRepository {

  /** The entity kinds with a history, with their table and id column. */
  public enum Entity {
    LEDGER("ledger", "ledger.ledgers", "ledger_id"),
    BALANCE("balance", "ledger.balances", "balance_id"),
    TRANSACTION("transaction", "ledger.transactions", "transaction_id");

    private final String type;
    private final String table;
    private final String idColumn;

    Entity(String type, String table, String idColumn) {
      this.type = type;
      this.table = table;
      this.idColumn = idColumn;
    }

    /** The {@code entity_type} value stored in the history. */
    public String type() {
      return type;
    }
  }

  /**
   * One stored change.
   *
   * @param oldValue the {@code meta_data} before the change, decoded
   * @param newValue the {@code meta_data} after it, decoded
   */
  public record Row(
      long id,
      String entityType,
      String entityId,
      String changedBy,
      Instant changedAt,
      @Nullable Object oldValue,
      @Nullable Object newValue) {}

  static final String PAGE =
      """
      SELECT id, entity_type, entity_id, changed_by, changed_at,
             CAST(old_value AS text), CAST(new_value AS text)
      FROM ledger.metadata_history
      WHERE entity_type = :type AND entity_id = :id
      ORDER BY id
      LIMIT :limit OFFSET :offset
      """;

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private final EntityManager entityManager;

  public MetadataHistoryRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Whether the bound tenant has {@code entity} {@code id}. */
  public boolean exists(Entity entity, String id) {
    Object found =
        entityManager
            .createNativeQuery(
                "SELECT EXISTS (SELECT 1 FROM "
                    + entity.table
                    + " WHERE "
                    + entity.idColumn
                    + " = :id)")
            .setParameter("id", id)
            .getSingleResult();
    return Boolean.TRUE.equals(found);
  }

  /** The changes of {@code entity} {@code id}, oldest first. */
  public List<Row> page(Entity entity, String id, int limit, long offset) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(PAGE)
            .setParameter("type", entity.type)
            .setParameter("id", id)
            .setParameter("limit", limit)
            .setParameter("offset", offset)
            .getResultList();
    List<Row> result = new ArrayList<>(rows.size());
    for (Object[] r : rows) {
      result.add(
          new Row(
              ((Number) r[0]).longValue(),
              (String) r[1],
              (String) r[2],
              (String) r[3],
              instant(r[4]),
              decode((String) r[5]),
              decode((String) r[6])));
    }
    return result;
  }

  private static Instant instant(Object value) {
    return switch (value) {
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case java.sql.Timestamp t -> t.toInstant();
      default -> throw new IllegalStateException("unexpected changed_at type " + value.getClass());
    };
  }

  private static @Nullable Object decode(@Nullable String json) {
    return json == null ? null : JSON.readValue(json, Object.class);
  }
}
