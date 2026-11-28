package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The task a partition worker receives for a queued transaction (04 §3.1, 09 §2). It only points at
 * Postgres: the worker re-reads the QUEUED parent and never trusts the payload for amounts or
 * parties.
 *
 * @param transactionId the queue copy's id, fixed when the transaction is accepted, so a task
 *     delivered twice still writes one queue copy
 * @param parentTransactionId the QUEUED parent
 * @param attempt delivery attempts by the worker so far (0 when enqueued)
 * @param traceparent the W3C trace context of the accepting request, if any
 */
public record TransactionTask(
    String tenantId,
    String transactionId,
    String parentTransactionId,
    Instant enqueuedAt,
    int attempt,
    @Nullable String traceparent) {

  public static final String TENANT_ID = "tenant_id";
  public static final String TRANSACTION_ID = "transaction_id";
  public static final String PARENT_TRANSACTION_ID = "parent_transaction_id";
  public static final String ENQUEUED_AT = "enqueued_at";
  public static final String ATTEMPT = "attempt";
  public static final String TRACEPARENT = "traceparent";

  /** The task as flat string fields: the Redis Stream entry. {@code traceparent} only if set. */
  public Map<String, String> toFields() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(TENANT_ID, tenantId);
    fields.put(TRANSACTION_ID, transactionId);
    fields.put(PARENT_TRANSACTION_ID, parentTransactionId);
    fields.put(ENQUEUED_AT, enqueuedAt.toString());
    fields.put(ATTEMPT, Integer.toString(attempt));
    if (traceparent != null) {
      fields.put(TRACEPARENT, traceparent);
    }
    return fields;
  }

  /**
   * Reads a task from {@link #toFields()} output (string values) or from a JSON payload (an int
   * {@code attempt}); other keys are ignored.
   *
   * @throws IllegalArgumentException when a required field is missing or malformed
   */
  public static TransactionTask fromFields(Map<String, ?> fields) {
    try {
      Object traceparent = fields.get(TRACEPARENT);
      return new TransactionTask(
          required(fields, TENANT_ID),
          required(fields, TRANSACTION_ID),
          required(fields, PARENT_TRANSACTION_ID),
          Instant.parse(required(fields, ENQUEUED_AT)),
          Integer.parseInt(required(fields, ATTEMPT)),
          traceparent == null ? null : traceparent.toString());
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("malformed transaction task: " + e.getMessage(), e);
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
