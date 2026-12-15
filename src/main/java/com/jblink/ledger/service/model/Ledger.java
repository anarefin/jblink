package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A ledger as clients see it (01 §3.1): the general ledger's id is already {@code
 * general_ledger_id}.
 */
public record Ledger(
    String ledgerId, String name, Instant createdAt, Map<String, Object> metaData) {

  public Ledger {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }
}
