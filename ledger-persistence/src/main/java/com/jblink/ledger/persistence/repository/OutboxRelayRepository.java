package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.entity.OutboxEventRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox relay's view of {@code ledger.outbox_events} (04 §8, port of Jblink {@code
 * database/lineage.go:279-380}), over the {@code ledger_admin} pool: the relay serves every tenant
 * and binds each row's tenant when it dispatches. Callers run inside {@link
 * AdminDatabase#TRANSACTION_MANAGER} transactions. Times come from the database clock.
 */
@Repository
public class OutboxRelayRepository {

  private static final String COLUMNS =
      "o.id, o.tenant_id, o.event_type, o.aggregate_type, o.aggregate_id, o.dedup_key, o.payload,"
          + " o.status, o.attempts, o.max_attempts, o.created_at";

  /**
   * An undelivered event of the same aggregate with a lower id that this claim does not also take
   * (held by another relay, or backing off) holds the later ones back, so an aggregate's events are
   * delivered in id order across relays and the fast path (04 §8; D-4 for ENQUEUE, whose aggregate
   * is the source balance). A {@code failed} event no longer holds anything back.
   */
  static final String EARLIER_UNDELIVERED =
      """
      NOT EXISTS (
          SELECT 1 FROM ledger.outbox_events p
          WHERE p.tenant_id = c.tenant_id AND p.aggregate_type = c.aggregate_type
            AND p.aggregate_id = c.aggregate_id AND p.id < c.id
            AND p.status IN ('pending', 'processing')
            AND p.id NOT IN (SELECT id FROM candidates))
      """;

  static final String CLAIM_DUE =
      """
      WITH candidates AS (
        SELECT id, tenant_id, aggregate_type, aggregate_id FROM ledger.outbox_events
        WHERE status IN ('pending', 'processing') AND next_attempt_at <= now()
          AND (locked_until IS NULL OR locked_until < now()) AND attempts < max_attempts
          AND event_type = ANY (string_to_array(?, ','))
        ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED),
      claimed AS (SELECT c.id FROM candidates c WHERE
      """
          + EARLIER_UNDELIVERED
          + """
          )
          UPDATE ledger.outbox_events o
          SET status = 'processing', locked_until = now() + ? * interval '1 millisecond'
          FROM claimed WHERE o.id = claimed.id
          """
          + "RETURNING "
          + COLUMNS;

  static final String CLAIM_IDS =
      """
      WITH candidates AS (
        SELECT id, tenant_id, aggregate_type, aggregate_id FROM ledger.outbox_events
        WHERE id = ANY (CAST(string_to_array(?, ',') AS bigint[])) AND status = 'pending'
          AND (locked_until IS NULL OR locked_until < now()) AND attempts < max_attempts
          AND event_type = ANY (string_to_array(?, ','))
        FOR UPDATE SKIP LOCKED),
      claimed AS (SELECT c.id FROM candidates c WHERE
      """
          + EARLIER_UNDELIVERED
          + """
          )
          UPDATE ledger.outbox_events o
          SET status = 'processing', locked_until = now() + ? * interval '1 millisecond'
          FROM claimed WHERE o.id = claimed.id
          """
          + "RETURNING "
          + COLUMNS;

  private static final TypeReference<Map<String, Object>> PAYLOAD = new TypeReference<>() {};
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private final JdbcClient jdbc;

  public OutboxRelayRepository(AdminDatabase adminDatabase) {
    this.jdbc = JdbcClient.create(adminDatabase.dataSource());
  }

  /**
   * Claims up to {@code limit} due events of {@code eventTypes} for {@code lease}, skipping rows
   * another relay holds; returned in {@code id} order.
   */
  public List<OutboxEventRow> claimDue(Collection<String> eventTypes, int limit, Duration lease) {
    if (eventTypes.isEmpty()) {
      return List.of();
    }
    return sorted(
        jdbc.sql(CLAIM_DUE)
            .params(String.join(",", eventTypes), limit, lease.toMillis())
            .query(OutboxRelayRepository::map)
            .list());
  }

  /** Claims those of {@code ids} that are still pending and unclaimed (the after-commit path). */
  public List<OutboxEventRow> claimIds(
      Collection<Long> ids, Collection<String> eventTypes, Duration lease) {
    if (ids.isEmpty() || eventTypes.isEmpty()) {
      return List.of();
    }
    String idList = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    return sorted(
        jdbc.sql(CLAIM_IDS)
            .params(idList, String.join(",", eventTypes), lease.toMillis())
            .query(OutboxRelayRepository::map)
            .list());
  }

  public int complete(long id) {
    return jdbc.sql(
            "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now(),"
                + " locked_until = NULL WHERE id = ? AND status <> 'completed'")
        .param(id)
        .update();
  }

  /** Makes the event due again after {@code backoff} without counting an attempt (a deferral). */
  public int defer(long id, String reason, Duration backoff) {
    return jdbc.sql(
            "UPDATE ledger.outbox_events SET status = 'pending',"
                + " next_attempt_at = now() + ? * interval '1 millisecond', locked_until = NULL,"
                + " last_error = ? WHERE id = ? AND status = 'processing'")
        .params(backoff.toMillis(), reason, id)
        .update();
  }

  /** Counts a failed attempt and makes the event due again after {@code backoff}. */
  public int retryLater(long id, String error, Duration backoff) {
    return jdbc.sql(
            "UPDATE ledger.outbox_events SET status = 'pending', attempts = attempts + 1,"
                + " next_attempt_at = now() + ? * interval '1 millisecond', locked_until = NULL,"
                + " last_error = ? WHERE id = ? AND status = 'processing'")
        .params(backoff.toMillis(), error, id)
        .update();
  }

  /** Counts the last failed attempt and parks the event as {@code failed}. */
  public int fail(long id, String error) {
    return jdbc.sql(
            "UPDATE ledger.outbox_events SET status = 'failed', attempts = attempts + 1,"
                + " locked_until = NULL, last_error = ? WHERE id = ? AND status = 'processing'")
        .params(error, id)
        .update();
  }

  /** Hands claimed events back untouched (no attempt counted), due immediately. */
  public int release(Collection<Long> ids) {
    if (ids.isEmpty()) {
      return 0;
    }
    return jdbc.sql(
            "UPDATE ledger.outbox_events SET status = 'pending', locked_until = NULL"
                + " WHERE id = ANY (CAST(string_to_array(?, ',') AS bigint[]))"
                + " AND status = 'processing'")
        .param(ids.stream().map(String::valueOf).collect(Collectors.joining(",")))
        .update();
  }

  /** Deletes up to {@code limit} events completed before {@code before}. */
  public int purgeCompletedBefore(Instant before, int limit) {
    return jdbc.sql(
            "DELETE FROM ledger.outbox_events WHERE id IN (SELECT id FROM ledger.outbox_events"
                + " WHERE status = 'completed' AND processed_at < ? LIMIT ?)")
        .params(OffsetDateTime.ofInstant(before, ZoneOffset.UTC), limit)
        .update();
  }

  /** Undelivered ({@code pending} or {@code processing}) events per event type. */
  public Map<String, Long> countUndelivered() {
    return jdbc
        .sql(
            "SELECT event_type, count(*) AS n FROM ledger.outbox_events"
                + " WHERE status IN ('pending', 'processing') GROUP BY event_type")
        .query((rs, row) -> Map.entry(rs.getString("event_type"), rs.getLong("n")))
        .list()
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static List<OutboxEventRow> sorted(List<OutboxEventRow> rows) {
    return rows.stream().sorted(Comparator.comparingLong(OutboxEventRow::id)).toList();
  }

  private static OutboxEventRow map(ResultSet rs, int row) throws SQLException {
    return new OutboxEventRow(
        rs.getLong("id"),
        rs.getString("tenant_id"),
        rs.getString("event_type"),
        rs.getString("aggregate_type"),
        rs.getString("aggregate_id"),
        rs.getString("dedup_key"),
        JSON.readValue(rs.getString("payload"), PAYLOAD),
        rs.getString("status"),
        rs.getInt("attempts"),
        rs.getInt("max_attempts"),
        rs.getObject("created_at", OffsetDateTime.class).toInstant());
  }
}
