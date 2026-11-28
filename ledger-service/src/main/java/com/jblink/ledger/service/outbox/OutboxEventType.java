package com.jblink.ledger.service.outbox;

/**
 * What an outbox event asks the relay to do (02 §2.15, 04 §8). Ticket 13 dispatches {@link
 * #ENQUEUE}; the others are delivered once their tickets register an {@link OutboxDispatcher}
 * (webhooks 26, hooks 27, monitors 28, search 33, lineage 37). Until then no such event is written.
 */
public enum OutboxEventType {
  /** Publish a queued transaction's task to its partition stream. */
  ENQUEUE,
  WEBHOOK,
  INDEX,
  HOOK,
  LINEAGE,
  MONITOR_EVAL,
  /** Schedule an inflight auto-void or auto-commit timer on the delay ZSET (ticket 21). */
  INFLIGHT_TIMER
}
