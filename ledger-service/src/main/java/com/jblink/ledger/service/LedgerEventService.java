package com.jblink.ledger.service;

import com.jblink.ledger.service.model.EventPage;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /events?after=<seq>&limit=&type=} (jledger 10, Q13, D-110.1): the bound tenant's
 * immutable event log, read by cursor. A product stores the last {@code seq} it handled and asks
 * for the events after it.
 */
public interface LedgerEventService {

  int DEFAULT_LIMIT = 20;
  int MAX_LIMIT = 100;

  /**
   * Up to {@code limit} events with {@code seq > after}, in {@code seq} order.
   *
   * @param after the cursor: 0 for the start of the log
   * @param limit 1 to {@link #MAX_LIMIT}
   * @param type only events of this type, such as {@code transaction.applied}; {@code null} for all
   * @return the events and the cursor for the next call (the last {@code seq} returned, or {@code
   *     after} when there is nothing new)
   */
  EventPage feed(long after, int limit, @Nullable String type);
}
