package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.LedgerEventRepository;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.model.EventPage;
import com.jblink.ledger.service.model.LedgerEvent;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The event feed (jledger 10) in one read-only transaction of the bound tenant (RLS). */
@Service
@Transactional(readOnly = true)
public class LedgerEventServiceImpl implements LedgerEventService {

  private final LedgerEventRepository events;

  public LedgerEventServiceImpl(LedgerEventRepository events) {
    this.events = events;
  }

  @Override
  public EventPage feed(long after, int limit, @Nullable String type) {
    List<LedgerEvent> page =
        events.page(after, limit, type).stream()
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
    return new EventPage(page, page.isEmpty() ? after : page.getLast().seq());
  }
}
