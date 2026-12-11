package com.jblink.ledger.service.impl;

import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * jledger ticket 03: the temporary {@link LedgerEventSink}. Webhooks are gone and {@code
 * ledger_events} does not exist yet, so every event is dropped. Ticket 10 deletes this class.
 */
@Component
class DiscardingLedgerEventSink implements LedgerEventSink {

  @Override
  public void emit(
      String event,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload) {
    // Intentionally empty until ticket 10.
  }
}
