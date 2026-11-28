package com.jblink.ledger.queue.producer;

import com.jblink.ledger.service.LineageProcessor;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;

/**
 * Delivers {@code LINEAGE} outbox events (ticket 37; 08 §6) to the {@link LineageProcessor}. The
 * outbox relay is the lineage processor's loop: it claims due events every {@code
 * ledger.outbox.poll-interval} (1 s) in batches of {@code batch-size} (100) under a {@code lease}
 * (30 s), binds each event's tenant, and parks an event as {@code failed} (counted in {@code
 * ledger.outbox.failed.total}) after {@code max-attempts} (5) failures. The after-commit fast path
 * delivers most events at once.
 */
public class LineageDispatcher implements OutboxDispatcher {

  private final LineageProcessor processor;

  public LineageDispatcher(LineageProcessor processor) {
    this.processor = processor;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.LINEAGE;
  }

  @Override
  public void dispatch(OutboxEvent event) {
    processor.process(event.id(), event.payload());
  }
}
