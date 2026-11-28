package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The outbox row writing shared by the event families ({@link TransactionEvents}, {@link
 * HookEvents}, {@link MonitorEvents}, {@link IdentityEvents}, {@link LineageEvents}): one row in
 * the caller's transaction (D-2), then {@link OutboxEventsWritten} for the after-commit fast path.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class OutboxWrites {

  static final String EVENT = "event";

  private final OutboxEventRepository outbox;
  private final OutboxProperties properties;
  private final ApplicationEventPublisher events;

  OutboxWrites(
      OutboxEventRepository outbox, OutboxProperties properties, ApplicationEventPublisher events) {
    this.outbox = outbox;
    this.properties = properties;
    this.events = events;
  }

  /** One row of {@code type}; not yet published. */
  long insert(
      OutboxEventType type,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload) {
    return outbox.insert(
        type.name(), aggregateType, aggregateId, dedupKey, payload, properties.maxAttempts());
  }

  /** A {@code WEBHOOK} row of {@code event} for {@code entityId}, deduplicated per event and id. */
  long webhook(
      String event,
      String aggregateType,
      String aggregateId,
      Map<String, Object> payload,
      String entityId) {
    return insert(
        OutboxEventType.WEBHOOK, aggregateType, aggregateId, event + ":" + entityId, payload);
  }

  /** Announces {@code written} for the after-commit fast path. */
  List<Long> publish(List<Long> written) {
    events.publishEvent(new OutboxEventsWritten(written));
    return written;
  }

  /** {@link #publish} of a single row. */
  long publish(long written) {
    return publish(List.of(written)).getFirst();
  }

  /** A webhook payload naming its event. */
  static Map<String, Object> payload(String event) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(EVENT, event);
    return payload;
  }
}
