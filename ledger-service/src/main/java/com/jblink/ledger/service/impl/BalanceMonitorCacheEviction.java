package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.BalanceMonitorCache;
import com.jblink.ledger.service.model.BalanceMonitorsChanged;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Evicts {@code ledger:{tenant}:monitors:{balanceId}} once a monitor change has committed (08 §3),
 * for every balance it concerned: a moved monitor leaves the old balance's list as well (Jblink
 * {@code UpdateMonitor}).
 */
@Component
public class BalanceMonitorCacheEviction {

  private final BalanceMonitorCache cache;

  public BalanceMonitorCacheEviction(BalanceMonitorCache cache) {
    this.cache = cache;
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onChanged(BalanceMonitorsChanged changed) {
    changed.balanceIds().forEach(id -> cache.evict(changed.tenantId(), id));
  }
}
