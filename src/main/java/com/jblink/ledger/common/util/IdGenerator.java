package com.jblink.ledger.common.util;

import java.util.UUID;

/** Public ids (ID-1, ID-2): {@code <prefix>_<uuid>}. Injected so tests can fix the clock. */
public interface IdGenerator {

  /** A new id such as {@code tnt_0193...}; {@code prefix} has no trailing underscore. */
  String next(String prefix);

  /**
   * A new bare UUID, for columns typed {@code uuid} (e.g. {@code ledger_events.event_id}). By
   * default the UUID part of {@link #next}; {@link UuidV7IdGenerator} makes one directly.
   *
   * @throws IllegalArgumentException when {@link #next} does not end in a UUID
   */
  default UUID nextUuid() {
    String id = next("u");
    return UUID.fromString(id.substring(id.indexOf('_') + 1));
  }
}
