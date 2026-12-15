package com.jblink.ledger.service;

import com.jblink.ledger.service.lock.BalanceLocker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.test.context.TestComponent;

/**
 * A JVM-local {@link BalanceLocker} for service tests (the Redisson adapter is in the {@code queue}
 * package, which the service tests do not load). {@link #refuseNext()} simulates a lock timeout.
 */
@TestComponent
public class InProcessBalanceLocker implements BalanceLocker {

  private final ConcurrentHashMap<String, Semaphore> locks = new ConcurrentHashMap<>();
  private final AtomicBoolean refuseNext = new AtomicBoolean();

  public void refuseNext() {
    refuseNext.set(true);
  }

  @Override
  public @Nullable Held tryAcquire(List<String> keys, Duration wait, Duration lease)
      throws InterruptedException {
    if (refuseNext.getAndSet(false)) {
      return null;
    }
    long deadline = System.nanoTime() + wait.toNanos();
    List<Semaphore> held = new ArrayList<>();
    for (String key : keys) {
      Semaphore s = locks.computeIfAbsent(key, k -> new Semaphore(1));
      if (!s.tryAcquire(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
        held.forEach(Semaphore::release);
        return null;
      }
      held.add(s);
    }
    return () -> held.forEach(Semaphore::release);
  }
}
