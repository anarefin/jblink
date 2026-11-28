package com.jblink.ledger.service.outbox;

import java.util.List;

/**
 * Published inside the database transaction that wrote outbox events (04 §3.2 step 2); {@link
 * OutboxFastPath} delivers them once that transaction has committed.
 */
public record OutboxEventsWritten(List<Long> ids) {

  public OutboxEventsWritten {
    ids = List.copyOf(ids);
  }
}
