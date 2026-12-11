package com.jblink.ledger.service.impl;

import java.util.Map;

/**
 * Where the ledger's own events go: {@code transaction.<status>}, {@code
 * bulk_transaction.<status>}, {@code balance.monitor}, {@code <entity>.metadata.updated} and the
 * rest, each keeping the name the upstream product Blnk gave it ({@link
 * com.jblink.ledger.service.domain.LedgerEventNames}).
 *
 * <p>Ticket 03 removed webhooks (Q13); ticket 10 made {@link LedgerEventLog} the sink, which
 * appends each event to {@code ledger_events} with the tenant's next {@code seq} (D-110.1). Every
 * call is made inside the database transaction of the change it reports.
 */
interface LedgerEventSink {

  /**
   * Records {@code event}.
   *
   * @param aggregateType what the event is ordered on, such as {@code transaction}
   * @param aggregateId the entity whose events keep their order
   * @param dedupKey the same key for a replayed write of the same event
   * @param payload the event body; it names the event under {@code event}
   */
  void emit(
      String event,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload);
}
