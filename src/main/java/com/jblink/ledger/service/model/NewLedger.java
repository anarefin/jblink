package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code POST /ledgers} (05 §2): a name and optional metadata. */
public record NewLedger(String name, Map<String, Object> metaData) {

  public NewLedger {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }
}
