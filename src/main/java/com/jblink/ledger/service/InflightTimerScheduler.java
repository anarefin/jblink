package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightTimer;

/**
 * Where inflight auto-void and auto-commit timers wait until due (03 §7 IF-11, 04 §5; ticket 21): a
 * delay ZSET whose mover adds due timers to {@code ledger:q:inflight-expiry}. An adapter in the
 * {@code queue} package implements it on Redis.
 */
public interface InflightTimerScheduler {

  /**
   * Schedules {@code timer} at its due time, once: while the same task id is still waiting, a
   * repeat (an outbox redelivery) keeps the one pending timer.
   *
   * @return {@code false} when the timer was already pending and nothing was added
   */
  boolean schedule(InflightTimer timer);

  /**
   * Schedules {@code timer} again even if its task id is still marked pending: the recovery path
   * (the sweeper, ticket 17) for a timer Redis lost. A duplicate delivery is harmless: the timer's
   * child reference is deterministic.
   */
  void reschedule(InflightTimer timer);
}
