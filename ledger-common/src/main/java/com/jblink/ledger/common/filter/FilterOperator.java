package com.jblink.ledger.common.filter;

import java.util.Locale;
import java.util.Optional;

/** The filter operators of 05 §13 (Jblink {@code operators.go}). */
public enum FilterOperator {
  EQ,
  NE,
  GT,
  GTE,
  LT,
  LTE,
  IN,
  BETWEEN,
  LIKE,
  ILIKE,
  ISNULL,
  ISNOTNULL;

  /** The list Jblink names in its error messages. */
  public static final String ALLOWED =
      "eq, ne, gt, gte, lt, lte, in, between, like, ilike, isnull, isnotnull";

  /** The wire name, such as {@code gte}. */
  public String wireName() {
    return name().toLowerCase(Locale.ROOT);
  }

  /** Whether the operator takes no operand. */
  public boolean isNullCheck() {
    return this == ISNULL || this == ISNOTNULL;
  }

  /** Whether the operator reads {@code values} rather than {@code value}. */
  public boolean takesValues() {
    return this == IN || this == BETWEEN;
  }

  /** Case-insensitive, with Jblink's aliases {@code neq}, {@code gteq} and {@code lteq}. */
  public static Optional<FilterOperator> resolve(String name) {
    return Optional.ofNullable(
        switch (name.toLowerCase(Locale.ROOT)) {
          case "eq" -> EQ;
          case "ne", "neq" -> NE;
          case "gt" -> GT;
          case "gte", "gteq" -> GTE;
          case "lt" -> LT;
          case "lte", "lteq" -> LTE;
          case "in" -> IN;
          case "between" -> BETWEEN;
          case "like" -> LIKE;
          case "ilike" -> ILIKE;
          case "isnull" -> ISNULL;
          case "isnotnull" -> ISNOTNULL;
          default -> null;
        });
  }
}
