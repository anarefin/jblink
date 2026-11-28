package com.jblink.ledger.common.util;

/** Public ids (ID-1, ID-2): {@code <prefix>_<uuid>}. Injected so tests can fix the clock. */
public interface IdGenerator {

  /** A new id such as {@code tnt_0193...}; {@code prefix} has no trailing underscore. */
  String next(String prefix);
}
