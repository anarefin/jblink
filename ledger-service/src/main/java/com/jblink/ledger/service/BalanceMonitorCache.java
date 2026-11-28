package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BalanceMonitor;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The monitors of one balance, cached for evaluation (08 §3, 07 §3) under {@code
 * ledger:{tenant}:monitors:{balanceId}} for {@link #TTL} by an adapter in {@code ledger-queue}.
 * Entries are evicted once a create, update or delete of one of the balance's monitors has
 * committed. A cache failure degrades to a miss; it never fails an evaluation.
 */
public interface BalanceMonitorCache {

  Duration TTL = Duration.ofMinutes(5);

  Optional<List<BalanceMonitor>> get(String tenantId, String balanceId);

  void put(String tenantId, String balanceId, List<BalanceMonitor> monitors);

  void evict(String tenantId, String balanceId);
}
