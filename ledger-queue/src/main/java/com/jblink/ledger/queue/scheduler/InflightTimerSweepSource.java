package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.service.InflightTimerRecovery;
import com.jblink.ledger.service.InflightTimerScheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Inflight auto-commit and auto-expiry timers (ticket 21, 04 §5) overdue by more than {@code
 * scheduled-grace} whose hold is still unresolved: {@link InflightTimerRecovery} rebuilds them from
 * the {@code inflight_*_date} columns and each is handed back to the {@link
 * InflightTimerScheduler}. A timer that in fact still fires is harmless: its child reference is
 * deterministic.
 */
public class InflightTimerSweepSource implements SweepSource {

  private final InflightTimerRecovery timers;
  private final ObjectProvider<InflightTimerScheduler> scheduler;
  private final Duration grace;
  private final int batchSize;

  public InflightTimerSweepSource(
      InflightTimerRecovery timers,
      ObjectProvider<InflightTimerScheduler> scheduler,
      Duration grace,
      int batchSize) {
    this.timers = timers;
    this.scheduler = scheduler;
    this.grace = grace;
    this.batchSize = batchSize;
  }

  @Override
  public String name() {
    return "inflight_timer";
  }

  @Override
  public List<Item> overdue(String tenantId, Instant now) {
    InflightTimerScheduler target = scheduler.getIfAvailable();
    if (target == null) {
      return List.of();
    }
    return timers.overdue(now.minus(grace), batchSize).stream()
        .map(timer -> new Item(timer.taskId(), () -> target.reschedule(timer)))
        .toList();
  }
}
