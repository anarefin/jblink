package com.jblink.ledger.queue.producer;

import com.jblink.ledger.service.InflightTimerScheduler;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;

/**
 * Delivers {@code INFLIGHT_TIMER} outbox events (ticket 21; 04 §5): the timer a hold recorded in
 * its own transaction goes to the {@link InflightTimerScheduler}. A repeated delivery keeps one
 * pending timer (the scheduler's dedup). An event whose payload names another tenant is refused.
 */
public class InflightTimerDispatcher implements OutboxDispatcher {

  private final InflightTimerScheduler scheduler;

  public InflightTimerDispatcher(InflightTimerScheduler scheduler) {
    this.scheduler = scheduler;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.INFLIGHT_TIMER;
  }

  @Override
  public void dispatch(OutboxEvent event) {
    InflightTimer timer = InflightTimer.fromFields(event.payload());
    if (!timer.tenantId().equals(event.tenantId())) {
      throw new IllegalArgumentException(
          "INFLIGHT_TIMER event " + event.id() + " names another tenant");
    }
    scheduler.schedule(timer);
  }
}
