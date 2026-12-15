package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BalanceMonitor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.TestComponent;

/** JVM-local {@link BalanceMonitorCache} for service tests (the Redis adapter is in queue). */
@TestComponent
public class InProcessBalanceMonitorCache implements BalanceMonitorCache {

  private final Map<String, List<BalanceMonitor>> entries = new ConcurrentHashMap<>();
  private final AtomicInteger evictions = new AtomicInteger();

  @Override
  public Optional<List<BalanceMonitor>> get(String balanceId) {
    return Optional.ofNullable(entries.get(balanceId));
  }

  @Override
  public void put(String balanceId, List<BalanceMonitor> monitors) {
    entries.put(balanceId, List.copyOf(monitors));
  }

  @Override
  public void evict(String balanceId) {
    evictions.incrementAndGet();
    entries.remove(balanceId);
  }

  public boolean isCached(String balanceId) {
    return entries.containsKey(balanceId);
  }
}
