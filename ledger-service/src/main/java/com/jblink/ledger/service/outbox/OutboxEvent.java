package com.jblink.ledger.service.outbox;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A claimed outbox event (02 §2.15) handed to its {@link OutboxDispatcher}.
 *
 * @param attempts failed attempts so far
 */
public record OutboxEvent(
    long id,
    String tenantId,
    OutboxEventType type,
    String aggregateType,
    String aggregateId,
    @Nullable String dedupKey,
    Map<String, Object> payload,
    int attempts,
    int maxAttempts,
    Instant createdAt) {

  public OutboxEvent {
    payload = Collections.unmodifiableMap(new LinkedHashMap<>(payload));
  }
}
