package com.jblink.ledger.service.outbox;

/**
 * What an outbox event asks the relay to do (02 §2.15, 04 §8). Ticket 13 dispatches {@link
 * #ENQUEUE}; the others are delivered once their tickets register an {@link OutboxDispatcher}
 * (monitors 28). Until then no such event is written. jledger ticket 03 removed WEBHOOK and HOOK
 * (migration V103.1 deletes their rows). Internal work only: every event a product reads goes to
 * {@code ledger_events} (jledger 11, D-111.1), and {@code OutboxEventTypeTest} refuses a push type.
 */
public enum OutboxEventType {
  /** Publish a queued transaction's task to its partition stream. */
  ENQUEUE,
  MONITOR_EVAL,
  /** Schedule an inflight auto-void or auto-commit timer on the delay ZSET (ticket 21). */
  INFLIGHT_TIMER
}
