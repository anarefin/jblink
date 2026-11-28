package com.jblink.ledger.service.model;

import com.jblink.ledger.common.util.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A queued inflight action on {@code ledger:q:inflight-commit} (03 §7 IF-7; Jblink {@code
 * InflightActionPayload}, {@code queue.go:70}). Like {@link TransactionTask} it only points at
 * Postgres: the worker re-reads the hold.
 *
 * @param transactionId the action's target, as the caller named it
 * @param preciseAmount the caller's {@code precise_amount} in minor units; {@code null} for the
 *     full remainder, or when {@code amount} is set
 * @param amount the caller's {@code amount} in major units, converted at each leg's own precision
 *     by the worker as the sync path converts it (IF-5); {@code null} when not sent
 * @param reference the caller's reference, if any
 * @param actionId the caller's reference, else an {@code act_} id fixed at enqueue time; it seeds
 *     the deterministic child references, so a redelivered task settles each leg once
 */
public record InflightActionTask(
    String tenantId,
    String transactionId,
    InflightAction action,
    @Nullable BigInteger preciseAmount,
    @Nullable BigDecimal amount,
    @Nullable String reference,
    String actionId,
    Instant enqueuedAt) {

  public static final String TASK_ID_PREFIX = "inflight-action:";

  static final String TENANT_ID = "tenant_id";
  static final String TRANSACTION_ID = "transaction_id";
  static final String ACTION = "action";
  static final String PRECISE_AMOUNT = "precise_amount";
  static final String AMOUNT = "amount";
  static final String REFERENCE = "reference";
  static final String ACTION_ID = "action_id";
  static final String TASK_ID = "task_id";
  static final String ENQUEUED_AT = "enqueued_at";

  /** {@code inflight-action:<txnId>} (IF-7): one pending action per transaction. */
  public String taskId() {
    return TASK_ID_PREFIX + transactionId;
  }

  /**
   * The stream entry; {@code precise_amount} {@code "0"} means the full remainder, as in Jblink.
   */
  public Map<String, String> toFields() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(TENANT_ID, tenantId);
    fields.put(TASK_ID, taskId());
    fields.put(TRANSACTION_ID, transactionId);
    fields.put(ACTION, action.wire());
    fields.put(PRECISE_AMOUNT, preciseAmount == null ? "0" : preciseAmount.toString());
    if (amount != null) {
      fields.put(AMOUNT, Money.plain(amount));
    }
    if (reference != null) {
      fields.put(REFERENCE, reference);
    }
    fields.put(ACTION_ID, actionId);
    fields.put(ENQUEUED_AT, enqueuedAt.toString());
    return fields;
  }

  /**
   * Reads {@link #toFields()} output.
   *
   * @throws IllegalArgumentException when a field is missing or malformed
   */
  public static InflightActionTask fromFields(Map<String, String> fields) {
    try {
      String amount = required(fields, PRECISE_AMOUNT);
      if (amount.length() > 80) {
        throw new IllegalArgumentException("precise_amount too long");
      }
      BigInteger precise = new BigInteger(amount);
      if (precise.signum() < 0) {
        throw new IllegalArgumentException("negative precise_amount");
      }
      String rawAmount = fields.get(AMOUNT);
      BigDecimal major = null;
      if (rawAmount != null) {
        if (rawAmount.length() > 120) {
          throw new IllegalArgumentException("amount too long");
        }
        major = new BigDecimal(rawAmount);
        if (major.signum() <= 0 || !Money.isBounded(major)) {
          throw new IllegalArgumentException("amount out of range");
        }
      }
      return new InflightActionTask(
          required(fields, TENANT_ID),
          required(fields, TRANSACTION_ID),
          InflightAction.fromWire(required(fields, ACTION))
              .orElseThrow(() -> new IllegalArgumentException("unknown action")),
          precise.signum() == 0 ? null : precise,
          major,
          fields.get(REFERENCE),
          required(fields, ACTION_ID),
          Instant.parse(required(fields, ENQUEUED_AT)));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("malformed inflight action task: " + e.getMessage(), e);
    }
  }

  private static String required(Map<String, String> fields, String key) {
    String value = fields.get(key);
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("missing " + key);
    }
    return value;
  }
}
