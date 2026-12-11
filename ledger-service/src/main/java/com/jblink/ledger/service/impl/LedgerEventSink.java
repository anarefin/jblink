package com.jblink.ledger.service.impl;

import java.util.Map;

/**
 * Where the ledger's own events go: {@code transaction.<status>}, {@code
 * bulk_transaction.<status>}, {@code balance.monitor}, {@code <entity>.metadata.updated} and the
 * rest, each named in Blnk's terms ({@link com.jblink.ledger.service.domain.LedgerEventNames}).
 *
 * <p><b>Seam for jledger ticket 10.</b> Ticket 03 removed webhooks (Q13), so these events used to
 * become {@code WEBHOOK} outbox rows and now reach {@link DiscardingLedgerEventSink}, which drops
 * them. Ticket 10 replaces that bean with one that inserts each event into {@code ledger_events}.
 * Every call is made inside the database transaction of the change it reports.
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
