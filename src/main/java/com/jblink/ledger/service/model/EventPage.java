package com.jblink.ledger.service.model;

import java.util.List;

/**
 * One page of the event feed (jledger 10).
 *
 * @param nextCursor pass as {@code after} on the next call: the last {@code seq} returned, or the
 *     cursor asked for when the page is empty
 */
public record EventPage(List<LedgerEvent> events, long nextCursor) {

  public EventPage {
    events = List.copyOf(events);
  }
}
