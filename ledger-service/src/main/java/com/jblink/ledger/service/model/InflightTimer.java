package com.jblink.ledger.service.model;

import com.jblink.ledger.service.domain.InflightKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An auto-void or auto-commit of an inflight hold (03 §7 IF-11, 04 §5; ticket 21): at {@code
 * inflight_expiry_date} the remainder is voided, at {@code inflight_commit_date} it is committed.
 * Like {@link InflightActionTask} it only points at Postgres; the timer dates stay in the hold's
 * columns as the durable record.
 *
 * @param transactionId the INFLIGHT row (a sync hold, a queued hold's queue copy, a split leg)
 * @param action {@link InflightAction#VOID} for expiry, {@link InflightAction#COMMIT} for commit
 * @param dueAt the hold's date; a date already passed is due at once
 */
public record InflightTimer(
    String tenantId, String transactionId, InflightAction action, Instant dueAt) {

  /** The stream timers are delivered to when due (09 §1.1 {@code ledger.queue.names.*}). */
  public static final String STREAM = "ledger:q:inflight-expiry";

  /** The action id seeding the timer's child references: {@code <leg>_<void|commit>_timer}. */
  public static final String ACTION_ID = "timer";

  static final String EXPIRY_SUFFIX = ":expiry";
  static final String TENANT_ID = "tenant_id";
  static final String TASK_ID = "task_id";
  static final String TRANSACTION_ID = "transaction_id";
  static final String ACTION = "action";
  static final String DUE_AT = "due_at";

  /** The timers a hold recorded with these dates gets: expiry first, then commit. */
  public static List<InflightTimer> of(
      String tenantId,
      String transactionId,
      @Nullable Instant expiryDate,
      @Nullable Instant commitDate) {
    List<InflightTimer> timers = new ArrayList<>(2);
    if (expiryDate != null) {
      timers.add(new InflightTimer(tenantId, transactionId, InflightAction.VOID, expiryDate));
    }
    if (commitDate != null) {
      timers.add(new InflightTimer(tenantId, transactionId, InflightAction.COMMIT, commitDate));
    }
    return timers;
  }

  /** 04 §5: {@code <txnId>} for an auto-commit, {@code <txnId>:expiry} for an auto-void. */
  public String taskId() {
    return action == InflightAction.VOID ? transactionId + EXPIRY_SUFFIX : transactionId;
  }

  /** How long until the timer is due on {@code clock}; zero once due. */
  public Duration delay(Clock clock) {
    Duration d = Duration.between(clock.instant(), dueAt);
    return d.isNegative() ? Duration.ZERO : d;
  }

  public boolean isDue(Clock clock) {
    return !dueAt.isAfter(clock.instant());
  }

  /**
   * The reference of the child this timer writes on {@code legId}: deterministic, so a redelivered
   * timer meets its earlier child on {@code uq_txn_reference} and has no second effect (CG-2).
   */
  public String childReference(String legId) {
    return InflightKeys.deterministic(legId, action, ACTION_ID);
  }

  /** The stream entry (and outbox payload); the same timer always gives the same fields. */
  public Map<String, String> toFields() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(TENANT_ID, tenantId);
    fields.put(TASK_ID, taskId());
    fields.put(TRANSACTION_ID, transactionId);
    fields.put(ACTION, action.wire());
    fields.put(DUE_AT, dueAt.toString());
    return fields;
  }

  /**
   * Reads {@link #toFields()} output; values may be any objects (an outbox JSON payload).
   *
   * @throws IllegalArgumentException when a field is missing or malformed
   */
  public static InflightTimer fromFields(Map<String, ?> fields) {
    try {
      return new InflightTimer(
          required(fields, TENANT_ID),
          required(fields, TRANSACTION_ID),
          InflightAction.fromWire(required(fields, ACTION))
              .orElseThrow(() -> new IllegalArgumentException("unknown action")),
          Instant.parse(required(fields, DUE_AT)));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("malformed inflight timer: " + e.getMessage(), e);
    }
  }

  private static String required(Map<String, ?> fields, String key) {
    Object value = fields.get(key);
    if (value == null || value.toString().isBlank()) {
      throw new IllegalArgumentException("missing " + key);
    }
    return value.toString();
  }
}
