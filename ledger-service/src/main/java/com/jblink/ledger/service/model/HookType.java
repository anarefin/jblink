package com.jblink.ledger.service.model;

import java.util.Optional;

/** When a hook is called (08 §2, D-12). */
public enum HookType {
  /** Queued at the start of execution; never blocks or changes the transaction (default). */
  PRE_TRANSACTION,
  /** Written to the outbox with the transaction's commit, then called. */
  POST_TRANSACTION;

  /** The type named exactly {@code name}, if any. */
  public static Optional<HookType> parse(String name) {
    for (HookType t : values()) {
      if (t.name().equals(name)) {
        return Optional.of(t);
      }
    }
    return Optional.empty();
  }
}
