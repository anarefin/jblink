package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.util.RedisKeys;
import java.util.Collection;
import java.util.List;

/**
 * The distributed balance-lock keys (04 §2, CG-1; ruling 9): {@code
 * ledger:lock:balance:{balanceId}}, deduplicated and sorted lexicographically so that every caller
 * acquires them in the same order and crossing pairs cannot deadlock (Jblink {@code
 * internal/lock/lock.go NewMultiLocker}).
 */
public final class BalanceLockKeys {

  private BalanceLockKeys() {}

  public static List<String> of(Collection<String> balanceIds) {
    return balanceIds.stream().map(RedisKeys::balanceLock).distinct().sorted().toList();
  }
}
