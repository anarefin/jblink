package com.jblink.ledger.service;

import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import java.util.List;
import java.util.Optional;

/**
 * The cache of each tenant's active hooks per type (08 §2; implemented over Redis in {@code
 * ledger-queue}, 5-minute TTL, tenant-prefixed keys). Without one every lookup reads the database.
 * Implementations degrade to a miss when the cache cannot answer.
 */
public interface HookCache {

  Optional<List<Hook>> get(String tenantId, HookType type);

  void put(String tenantId, HookType type, List<Hook> hooks);

  /** Drops every cached entry of {@code tenantId}. */
  void evict(String tenantId);
}
