package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A balance monitor as clients see it (01 §3.5; Jblink {@code model.BalanceMonitor}). The stored
 * {@code call_back_url} is deliberately absent: it never leaves the service layer.
 *
 * @param conditionState the last evaluated truth value; {@code null} for a {@code level} monitor,
 *     which never records one (Jblink {@code resolveMonitorState})
 */
public record BalanceMonitor(
    String monitorId,
    String balanceId,
    @Nullable String description,
    Instant createdAt,
    Condition condition,
    String trigger,
    @Nullable Boolean conditionState) {

  /**
   * {@code balance.<field> <operator> precise_value}, {@code precise_value = value × precision}.
   */
  public record Condition(
      String field, String operator, BigDecimal value, long precision, BigInteger preciseValue) {}

  /** This monitor with {@code state} as its last evaluated value. */
  public BalanceMonitor withConditionState(boolean state) {
    return new BalanceMonitor(
        monitorId, balanceId, description, createdAt, condition, trigger, state);
  }
}
