package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.LedgerEventRepository;
import com.jblink.ledger.service.model.LedgerEvent;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** One page of the event feed, in one read-only transaction (jledger 10). */
@Component
@Transactional(readOnly = true)
class LedgerEventFeedReader {

  private final LedgerEventRepository events;

  LedgerEventFeedReader(LedgerEventRepository events) {
    this.events = events;
  }

  public List<LedgerEvent> page(long after, int limit, @Nullable String type) {
    return events.page(after, limit, type).stream()
        .map(r ->
            new LedgerEvent(
                r.seq(),
                r.eventId().toString(),
                r.type(),
                r.aggregateType(),
                r.aggregateId(),
                r.payload(),
                r.occurredAt()))
        .toList();
  }
}
