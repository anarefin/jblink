package com.jblink.ledger.service;

import java.util.Map;

/**
 * The fund-lineage processor (ticket 37; 08 §6, a port of Jblink {@code ProcessLineageFromOutbox}):
 * does the work of one {@code LINEAGE} outbox event for the bound tenant. Credits into a tracked
 * balance are mirrored into the provider's shadow and the identity's aggregate balance; debits from
 * a tracked balance are allocated over its providers and released, and received by a tracked
 * destination; the allocation is recorded on the original transaction.
 *
 * <p>Delivery is at least once: processing an event again posts nothing twice, because every
 * derived transaction has a reference derived from the original's, unique per tenant.
 */
public interface LineageProcessor {

  /**
   * Processes the {@code LINEAGE} event {@code eventId} with {@code payload}.
   *
   * @throws RuntimeException to have the event retried, for example while an earlier lineage event
   *     of the same balance is still undelivered
   */
  void process(long eventId, Map<String, Object> payload);
}
