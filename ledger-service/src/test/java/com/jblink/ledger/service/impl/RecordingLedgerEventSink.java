package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The {@link LedgerEventSink} of the service integration tests (jledger ticket 03): it hands each
 * event to the real {@link LedgerEventLog} (ticket 10) and also keeps each event whose transaction
 * commits, so the tests observe what the writers emit. An event emitted in a transaction that rolls
 * back is not kept.
 */
@Primary
@Component
class RecordingLedgerEventSink implements LedgerEventSink {

  /** One emitted event, with the tenant bound when it was emitted. */
  record Event(
      String tenantId,
      String event,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload) {}

  private static final Queue<Event> EVENTS = new ConcurrentLinkedQueue<>();

  private final LedgerEventLog log;

  RecordingLedgerEventSink(LedgerEventLog log) {
    this.log = log;
  }

  @Override
  public void emit(
      String event,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload) {
    log.emit(event, aggregateType, aggregateId, dedupKey, payload);
    Event e =
        new Event(
            TenantContext.current().orElse(""),
            event,
            aggregateType,
            aggregateId,
            dedupKey,
            new LinkedHashMap<>(payload));
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              keep(e);
            }
          });
    } else {
      keep(e);
    }
  }

  /** As the outbox did: one event per tenant and dedup key. */
  private static synchronized void keep(Event e) {
    boolean seen =
        EVENTS.stream()
            .anyMatch(k -> k.tenantId().equals(e.tenantId()) && k.dedupKey().equals(e.dedupKey()));
    if (!seen) {
      EVENTS.add(e);
    }
  }

  /** The committed events of {@code aggregateId}, in emission order. */
  static List<Event> of(String aggregateId) {
    return EVENTS.stream().filter(e -> e.aggregateId().equals(aggregateId)).toList();
  }

  /** The names of the committed events of {@code aggregateId}, in emission order. */
  static List<String> names(String aggregateId) {
    return of(aggregateId).stream().map(Event::event).toList();
  }

  /** The names of the committed events whose {@code transaction_id} is {@code transactionId}. */
  static List<String> ofTransaction(String transactionId) {
    return EVENTS.stream()
        .filter(e -> transactionId.equals(e.payload().get("transaction_id")))
        .map(Event::event)
        .toList();
  }
}
