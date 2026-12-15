package com.jblink.ledger.common.filter;

import java.util.Locale;
import java.util.Optional;

/** How the filters of one query combine; {@code and} by default. */
public enum LogicalOperator {
  AND,
  OR;

  /** Blank or {@code and} is {@link #AND}, {@code or} is {@link #OR}; anything else is empty. */
  public static Optional<LogicalOperator> resolve(String name) {
    return switch (name.trim().toLowerCase(Locale.ROOT)) {
      case "", "and" -> Optional.of(AND);
      case "or" -> Optional.of(OR);
      default -> Optional.empty();
    };
  }
}
