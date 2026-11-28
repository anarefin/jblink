package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.HookCache;
import com.jblink.ledger.service.model.HooksChanged;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Evicts a tenant's cached active hooks once a hook change has committed (08 §2), so the next
 * transaction reads the new definitions. A change that rolls back evicts nothing.
 */
@Component
public class HookCacheEviction {

  private final ObjectProvider<HookCache> cache;

  public HookCacheEviction(ObjectProvider<HookCache> cache) {
    this.cache = cache;
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onChanged(HooksChanged changed) {
    HookCache c = cache.getIfAvailable();
    if (c != null) {
      c.evict(changed.tenantId());
    }
  }
}
