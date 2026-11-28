package com.jblink.ledger.service.outbox;

/**
 * Delivers one {@link OutboxEventType} (04 §8). Register an implementation as a bean and the relay
 * routes that type to it: this is the hook for the WEBHOOK, INDEX, HOOK, LINEAGE and MONITOR_EVAL
 * tickets. The relay binds the event's tenant around {@link #dispatch}.
 *
 * <p>Delivery is at least once (CG-3): a dispatch that succeeded may be repeated if the relay dies
 * before it records the success, so consumers must be idempotent.
 */
public interface OutboxDispatcher {

  OutboxEventType type();

  /**
   * Delivers {@code event}. Returning normally marks it {@code completed}; throwing counts a failed
   * attempt.
   */
  void dispatch(OutboxEvent event) throws Exception;
}
