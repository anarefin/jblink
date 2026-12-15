package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightTimer;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.test.context.TestComponent;

/** A JVM-local {@link InflightTimerScheduler} for service tests: records what was rescheduled. */
@TestComponent
public class InProcessInflightTimerScheduler implements InflightTimerScheduler {

  private final List<InflightTimer> scheduled = new CopyOnWriteArrayList<>();

  @Override
  public boolean schedule(InflightTimer timer) {
    scheduled.add(timer);
    return true;
  }

  @Override
  public void reschedule(InflightTimer timer) {
    scheduled.add(timer);
  }

  /** Every timer scheduled since the last {@link #clear}. */
  public List<InflightTimer> scheduled() {
    return List.copyOf(scheduled);
  }

  public void clear() {
    scheduled.clear();
  }
}
