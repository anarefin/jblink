package com.jblink.ledger.service.outbox;

/**
 * Thrown by an {@link OutboxDispatcher} when its event cannot run yet but nothing is wrong with it,
 * for example a lineage event waiting for an older lineage event of the same balance (08 §6, item
 * 14). The relay makes the event due again after the first backoff step <b>without</b> counting an
 * attempt, so waiting never parks it. The wait is bounded because what it waits for is: an older
 * event either completes or is parked after its own {@code max_attempts}.
 */
public class OutboxDeferral extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public OutboxDeferral(String message) {
    super(message);
  }
}
