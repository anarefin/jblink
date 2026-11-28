package com.jblink.ledger.service.model;

import java.util.Set;

/**
 * Published inside a transaction that created, updated or deleted monitors of {@code balanceIds};
 * their cached monitor lists are evicted once it commits (08 §3).
 */
public record BalanceMonitorsChanged(String tenantId, Set<String> balanceIds) {

  public BalanceMonitorsChanged {
    balanceIds = Set.copyOf(balanceIds);
  }
}
