package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.BalanceMonitorRow;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * Balance monitors of the bound tenant (02 §2.6, ticket 28) through native SQL under RLS, including
 * the edge trigger's compare-and-swap (08 §3; Jblink {@code database/balance.go:1469} {@code
 * TransitionMonitorState}).
 */
@Repository
public class BalanceMonitorRepository {

  static final String COLUMNS =
      "monitor_id, balance_id, field, operator, value, precision, precise_value, description,"
          + " call_back_url, trigger_type, condition_state, state_version, created_at";

  static final String INSERT =
      """
      INSERT INTO ledger.balance_monitors
        (monitor_id, balance_id, field, operator, value, precision, precise_value, description,
         call_back_url, trigger_type)
      VALUES (:monitorId, :balanceId, :field, :operator, :value, :precision, :preciseValue,
        CAST(:description AS text), CAST(:callBackUrl AS text), :trigger)
      RETURNING
      """
          + COLUMNS;

  /**
   * Jblink {@code UpdateMonitor}: the edge state is re-armed (false, version 0) only when what the
   * monitor watches changes, so renaming a monitor never re-sends an alert already reported. {@code
   * call_back_url} is never rewritten.
   */
  static final String UPDATE =
      """
      UPDATE ledger.balance_monitors AS m
      SET balance_id = :balanceId, field = :field, operator = :operator, value = :value,
          description = CAST(:description AS text), precision = :precision,
          precise_value = :preciseValue, trigger_type = :trigger,
          condition_state = CASE WHEN n.rearm THEN FALSE ELSE m.condition_state END,
          state_version = CASE WHEN n.rearm THEN 0 ELSE m.state_version END,
          state_changed_at = CASE WHEN n.rearm THEN NULL ELSE m.state_changed_at END
      FROM (
        SELECT monitor_id,
               (balance_id, field, operator, precise_value, trigger_type)
                 IS DISTINCT FROM
               (CAST(:balanceId AS text), CAST(:field AS text), CAST(:operator AS text),
                CAST(:preciseValue AS numeric), CAST(:trigger AS text)) AS rearm
        FROM ledger.balance_monitors WHERE monitor_id = :monitorId
      ) AS n
      WHERE m.monitor_id = n.monitor_id
      """;

  /**
   * 08 §3: records {@code :state} as of balance version {@code :version} only when no evaluation of
   * a later (or the same) version got there first, and returns the state it replaced. The row lock
   * taken by the CTE serialises concurrent evaluations, and READ COMMITTED re-checks {@code
   * state_version} on the row the winner committed, so each balance version moves the state at most
   * once and an older version arriving late never moves it at all. {@code balance_id} is checked
   * too: versions count per balance, and a stale evaluation of a balance the monitor no longer
   * watches must not pin its version.
   */
  static final String TRANSITION =
      """
      WITH prev AS (
        SELECT monitor_id, condition_state FROM ledger.balance_monitors
        WHERE monitor_id = :monitorId AND balance_id = :balanceId AND state_version < :version
        FOR UPDATE
      )
      UPDATE ledger.balance_monitors m
      SET condition_state = :state, state_version = :version,
          state_changed_at = CASE WHEN m.condition_state IS DISTINCT FROM :state THEN now()
                                  ELSE m.state_changed_at END
      FROM prev WHERE m.monitor_id = prev.monitor_id
      RETURNING prev.condition_state
      """;

  private final EntityManager entityManager;

  public BalanceMonitorRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  public BalanceMonitorRow insert(
      String monitorId,
      String balanceId,
      String field,
      String operator,
      BigDecimal value,
      long precision,
      BigInteger preciseValue,
      @Nullable String description,
      @Nullable String callBackUrl,
      String trigger) {
    Object row =
        entityManager
            .createNativeQuery(INSERT)
            .setParameter("monitorId", monitorId)
            .setParameter("balanceId", balanceId)
            .setParameter("field", field)
            .setParameter("operator", operator)
            .setParameter("value", value)
            .setParameter("precision", precision)
            .setParameter("preciseValue", new BigDecimal(preciseValue))
            .setParameter("description", description)
            .setParameter("callBackUrl", callBackUrl)
            .setParameter("trigger", trigger)
            .getSingleResult();
    return toRow((Object[]) row);
  }

  public Optional<BalanceMonitorRow> findByMonitorId(String monitorId) {
    return select("WHERE monitor_id = :id", monitorId).stream().findFirst();
  }

  /** Every monitor of the tenant, oldest first. */
  public List<BalanceMonitorRow> findAll() {
    return select("", null);
  }

  /** The monitors of {@code balanceId}, oldest first. */
  public List<BalanceMonitorRow> findByBalanceId(String balanceId) {
    return select("WHERE balance_id = :id", balanceId);
  }

  /** {@link #UPDATE}; returns the rows changed (0 when the monitor is not the tenant's). */
  public int update(
      String monitorId,
      String balanceId,
      String field,
      String operator,
      BigDecimal value,
      long precision,
      BigInteger preciseValue,
      @Nullable String description,
      String trigger) {
    return entityManager
        .createNativeQuery(UPDATE)
        .setParameter("monitorId", monitorId)
        .setParameter("balanceId", balanceId)
        .setParameter("field", field)
        .setParameter("operator", operator)
        .setParameter("value", value)
        .setParameter("precision", precision)
        .setParameter("preciseValue", new BigDecimal(preciseValue))
        .setParameter("description", description)
        .setParameter("trigger", trigger)
        .executeUpdate();
  }

  public int delete(String monitorId) {
    return entityManager
        .createNativeQuery("DELETE FROM ledger.balance_monitors WHERE monitor_id = :id")
        .setParameter("id", monitorId)
        .executeUpdate();
  }

  /**
   * {@link #TRANSITION}.
   *
   * @return the state replaced, or empty when the CAS lost (a later version was already recorded,
   *     or the monitor no longer watches {@code balanceId})
   */
  public Optional<Boolean> transition(
      String monitorId, String balanceId, boolean state, long balanceVersion) {
    List<?> rows =
        entityManager
            .createNativeQuery(TRANSITION)
            .setParameter("monitorId", monitorId)
            .setParameter("balanceId", balanceId)
            .setParameter("state", state)
            .setParameter("version", balanceVersion)
            .getResultList();
    return rows.isEmpty() ? Optional.empty() : Optional.of((Boolean) rows.getFirst());
  }

  private List<BalanceMonitorRow> select(String where, @Nullable String id) {
    var query =
        entityManager.createNativeQuery(
            "SELECT " + COLUMNS + " FROM ledger.balance_monitors " + where + " ORDER BY id");
    if (id != null) {
      query.setParameter("id", id);
    }
    List<?> rows = query.getResultList();
    return rows.stream().map(r -> toRow((Object[]) r)).toList();
  }

  private static BalanceMonitorRow toRow(Object[] r) {
    return new BalanceMonitorRow(
        (String) r[0],
        (String) r[1],
        (String) r[2],
        (String) r[3],
        (BigDecimal) r[4],
        ((Number) r[5]).longValue(),
        ((BigDecimal) r[6]).toBigIntegerExact(),
        (String) r[7],
        (String) r[8],
        (String) r[9],
        (Boolean) r[10],
        ((Number) r[11]).longValue(),
        instant(r[12]));
  }

  private static Instant instant(Object value) {
    return switch (value) {
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case Timestamp t -> t.toInstant();
      default -> throw new IllegalStateException("unexpected created_at type " + value.getClass());
    };
  }
}
