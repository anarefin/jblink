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
 * {@code ledger.ledger_events} (jledger 10, V110.1, D-110.1), as native SQL.
 *
 * <p>Since ADR 0006 (V122.1) a change writes its events with {@link #insertPending} into {@code
 * ledger_event_inbox}, in its own transaction and without a seq. The event sequencer then gives
 * them their seqs with {@link #lockCounter}, {@link #sequenceBatch} and {@link #saveCounter}, in
 * one transaction of its own: only the sequencer locks the counter row, never a posting.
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
      INSERT INTO ledger.ledger_event_counters (id, last_seq)
      VALUES (TRUE, 0)
      ON CONFLICT (id) DO UPDATE SET last_seq = ledger.ledger_event_counters.last_seq
      RETURNING last_seq
      """;

  /**
   * An event waiting for its seq. A key already given a seq, or already waiting, is skipped: a
   * replayed write is recorded once.
   */
  static final String INSERT_PENDING =
      """
      INSERT INTO ledger.ledger_event_inbox
        (event_id, dedup_key, type, aggregate_type, aggregate_id, payload)
      SELECT :eventId, :key, :type, :aggregateType, :aggregateId, CAST(:payload AS jsonb)
      WHERE NOT EXISTS (SELECT 1 FROM ledger.ledger_event_keys k WHERE k.dedup_key = :key)
      ON CONFLICT (dedup_key) DO NOTHING
      """;

  /**
   * One batch of the sequencer, in commit order (ADR 0006). {@code ORDER_BY} is replaced by the
   * commit order, or by the xid order when {@code track_commit_timestamp} is off. Every waiting row
   * of the batch leaves the inbox; those whose key has no seq yet get the next ones, without gaps.
   * Returns the rows taken, the rows given a seq, and the earliest commit time among them.
   */
  static final String SEQUENCE_BATCH =
      """
      WITH batch AS MATERIALIZED (
        SELECT i.id, i.event_id, i.dedup_key, i.type, i.aggregate_type, i.aggregate_id, i.payload,
               i.occurred_at, i.xid, COMMITTED_AT AS committed_at
        FROM ledger.ledger_event_inbox i
        ORDER BY ORDER_BY
        LIMIT :limit
      ), fresh AS MATERIALIZED (
        SELECT b.*,
               CAST(:lastSeq AS bigint) + row_number() OVER (ORDER BY ORDER_BY_B) AS seq
        FROM batch b
        WHERE NOT EXISTS (
          SELECT 1 FROM ledger.ledger_event_keys k WHERE k.dedup_key = b.dedup_key)
      ), claimed AS (
        INSERT INTO ledger.ledger_event_keys (dedup_key, seq)
        SELECT dedup_key, seq FROM fresh
      ), appended AS (
        INSERT INTO ledger.ledger_events
          (event_id, seq, type, aggregate_type, aggregate_id, payload, occurred_at)
        SELECT event_id, seq, type, aggregate_type, aggregate_id, payload, occurred_at FROM fresh
      ), taken AS (
        DELETE FROM ledger.ledger_event_inbox i USING batch b WHERE i.id = b.id
      )
      SELECT (SELECT count(*) FROM batch), (SELECT count(*) FROM fresh),
             (SELECT min(committed_at) FROM fresh)
      """;

  static final String SEQUENCE_BATCH_BY_COMMIT =
      SEQUENCE_BATCH
          .replace("COMMITTED_AT", "pg_xact_commit_timestamp(CAST(i.xid AS xid))")
          .replace("ORDER_BY_B", "b.committed_at NULLS FIRST, b.xid, b.id")
          .replace("ORDER_BY", "committed_at NULLS FIRST, i.xid, i.id");

  static final String SEQUENCE_BATCH_BY_XID =
      SEQUENCE_BATCH
          .replace("COMMITTED_AT", "CAST(NULL AS timestamptz)")
          .replace("ORDER_BY_B", "b.xid, b.id")
          .replace("ORDER_BY", "i.xid, i.id");

  /** The result of one {@link #sequenceBatch}. */
  public record Batch(long taken, long sequenced, @Nullable Instant earliestCommit) {}

  /** The single counter row (V110.1). */
  static final String SAVE_COUNTER =
      """
      UPDATE ledger.ledger_event_counters SET last_seq = :seq WHERE id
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
   * Locks the counter row (creating it at 0 if missing) until the transaction ends, and returns the
   * last seq used. Only the event sequencer calls it (ADR 0006).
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
                    + " ON CONFLICT (dedup_key) DO NOTHING")
            .setParameter("key", dedupKey)
            .setParameter("seq", seq)
            .executeUpdate()
        == 1;
  }

  /** Writes one event to the inbox, in the caller's transaction (ADR 0006). */
  public void insertPending(
      UUID eventId,
      String dedupKey,
      String type,
      String aggregateType,
      String aggregateId,
      Map<String, Object> payload) {
    entityManager
        .createNativeQuery(INSERT_PENDING)
        .setParameter("eventId", eventId)
        .setParameter("key", dedupKey)
        .setParameter("type", type)
        .setParameter("aggregateType", aggregateType)
        .setParameter("aggregateId", aggregateId)
        .setParameter("payload", JSON.writeValueAsString(payload))
        .executeUpdate();
  }

  /** Whether Postgres records commit timestamps ({@code track_commit_timestamp}). */
  public boolean tracksCommitTimestamps() {
    Object on =
        entityManager
            .createNativeQuery("SELECT current_setting('track_commit_timestamp')")
            .getSingleResult();
    return "on".equals(on);
  }

  /**
   * Gives seqs after {@code lastSeq} to up to {@code limit} committed inbox rows, in commit order
   * (by xid when {@code byCommitTime} is false). Run after {@link #lockCounter}, in the same
   * transaction, and store the new last seq with {@link #saveCounter}.
   */
  public Batch sequenceBatch(long lastSeq, int limit, boolean byCommitTime) {
    Object[] row =
        (Object[])
            entityManager
                .createNativeQuery(byCommitTime ? SEQUENCE_BATCH_BY_COMMIT : SEQUENCE_BATCH_BY_XID)
                .setParameter("lastSeq", lastSeq)
                .setParameter("limit", limit)
                .getSingleResult();
    return new Batch(
        ((Number) row[0]).longValue(),
        ((Number) row[1]).longValue(),
        row[2] == null ? null : instant(row[2]));
  }

  /** Committed events still waiting for their seq. */
  public long inboxDepth() {
    return ((Number)
            entityManager
                .createNativeQuery("SELECT count(*) FROM ledger.ledger_event_inbox")
                .getSingleResult())
        .longValue();
  }

  /** Appends one event with its seq (tests and tools; the sequencer appends in bulk). */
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
                + " (event_id, seq, type, aggregate_type, aggregate_id, payload)"
                + " VALUES (:eventId, :seq, :type, :aggregateType, :aggregateId,"
                + " CAST(:payload AS jsonb))")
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
          "expected to update the event counter, updated " + updated + " rows");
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
