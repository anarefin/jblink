package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BalanceMonitor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** JVM-local {@link BalanceMonitorCache} for service tests (the Redis adapter is in queue). */
@Component
public class InProcessBalanceMonitorCache implements BalanceMonitorCache {

  private final Map<String, List<BalanceMonitor>> entries = new ConcurrentHashMap<>();
  private final AtomicInteger evictions = new AtomicInteger();

  @Override
  public Optional<List<BalanceMonitor>> get(String tenantId, String balanceId) {
    return Optional.ofNullable(entries.get(key(tenantId, balanceId)));
  }

  @Override
  public void put(String tenantId, String balanceId, List<BalanceMonitor> monitors) {
    entries.put(key(tenantId, balanceId), List.copyOf(monitors));
  }

  @Override
  public void evict(String tenantId, String balanceId) {
    evictions.incrementAndGet();
    entries.remove(key(tenantId, balanceId));
  }

  public boolean isCached(String tenantId, String balanceId) {
    return entries.containsKey(key(tenantId, balanceId));
  }

  private static String key(String tenantId, String balanceId) {
    return tenantId + "|" + balanceId;
  }
}
