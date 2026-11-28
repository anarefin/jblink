package com.jblink.ledger.persistence.entity;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A row of {@code ledger.outbox_events} (02 §2.15) as the relay claims it. */
public record OutboxEventRow(
    long id,
    String tenantId,
    String eventType,
    String aggregateType,
    String aggregateId,
    @Nullable String dedupKey,
    Map<String, Object> payload,
    String status,
    int attempts,
    int maxAttempts,
    Instant createdAt) {

  public OutboxEventRow {
    payload = Collections.unmodifiableMap(new LinkedHashMap<>(payload));
  }
}
