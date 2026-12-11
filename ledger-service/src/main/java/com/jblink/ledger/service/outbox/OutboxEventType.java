package com.jblink.ledger.service.outbox;

/**
 * What an outbox event asks the relay to do (02 §2.15, 04 §8). Ticket 13 dispatches {@link
 * #ENQUEUE}; the others are delivered once their tickets register an {@link OutboxDispatcher}
 * (monitors 28, search 33, lineage 37). Until then no such event is written. jledger ticket 03
 * removed WEBHOOK and HOOK (migration V103.1 deletes their rows).
 */
public enum OutboxEventType {
  /** Publish a queued transaction's task to its partition stream. */
  ENQUEUE,
  INDEX,
  LINEAGE,
  MONITOR_EVAL,
  /** Schedule an inflight auto-void or auto-commit timer on the delay ZSET (ticket 21). */
  INFLIGHT_TIMER
}
