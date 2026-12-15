package com.jblink.ledger.service.model;

import java.util.Locale;
import java.util.Optional;

/**
 * What {@code PUT /transactions/inflight/{id}} does to a hold (03 §7). A commit is stored as an
 * APPLIED child, a void as a VOID child (03 §1).
 */
public enum InflightAction {
  COMMIT,
  VOID;

  /** The wire value, {@code commit} or {@code void}, also used in queued child references. */
  public String wire() {
    return name().toLowerCase(Locale.ROOT);
  }

  /** {@code commit} or {@code void}, exactly; anything else is empty (IF-6). */
  public static Optional<InflightAction> fromWire(String value) {
    for (InflightAction a : values()) {
      if (a.wire().equals(value)) {
        return Optional.of(a);
      }
    }
    return Optional.empty();
  }
}
