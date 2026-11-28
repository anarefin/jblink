package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.util.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Balance-monitor rules (01 §3.5, 08 §3; Jblink {@code model/model.go:456} {@code
 * MonitorPreciseValue}, {@code :528} {@code CheckCondition}, {@code model/balance.go:76} {@code
 * NormalizeTrigger}). Conditions are compared on exact integers, never floating point.
 */
public final class MonitorConditions {

  public static final List<String> FIELDS =
      List.of(
          "debit_balance",
          "credit_balance",
          "balance",
          "inflight_debit_balance",
          "inflight_credit_balance",
          "inflight_balance");

  public static final List<String> OPERATORS = List.of(">", "<", ">=", "<=", "=", "!=");

  public static final String EDGE = "edge";
  public static final String LEVEL = "level";

  public static final String TRIGGER_MESSAGE = "trigger must be either \"edge\" or \"level\"";

  private MonitorConditions() {}

  public static boolean isField(@Nullable String field) {
    return field != null && FIELDS.contains(field);
  }

  public static boolean isOperator(@Nullable String operator) {
    return operator != null && OPERATORS.contains(operator);
  }

  /**
   * {@code edge} for a missing trigger (the default for new monitors), else the trigger itself.
   *
   * @throws IllegalArgumentException for anything but {@code edge} or {@code level}
   */
  public static String trigger(@Nullable String trigger) {
    if (trigger == null) {
      return EDGE;
    }
    if (EDGE.equals(trigger) || LEVEL.equals(trigger)) {
      return trigger;
    }
    throw new IllegalArgumentException(TRIGGER_MESSAGE);
  }

  /**
   * {@code round_half_up(value × precision)} (AM-8), a missing or 0 precision meaning 1. {@code
   * value} must have passed {@link Money#isBounded}.
   */
  public static BigInteger preciseValue(BigDecimal value, long precision) {
    return Money.preciseAmount(value, Money.normalizePrecision(precision));
  }

  /**
   * Whether {@code balance.<field> <operator> preciseValue} holds for {@code balance}.
   *
   * @throws IllegalArgumentException for an unknown field or operator
   */
  public static boolean holds(
      String field, String operator, BigInteger preciseValue, BalanceSnapshot balance) {
    int c = balance.field(field).compareTo(preciseValue);
    return switch (operator) {
      case ">" -> c > 0;
      case "<" -> c < 0;
      case ">=" -> c >= 0;
      case "<=" -> c <= 0;
      case "=" -> c == 0;
      case "!=" -> c != 0;
      default -> throw new IllegalArgumentException("not a monitor operator: " + operator);
    };
  }
}
