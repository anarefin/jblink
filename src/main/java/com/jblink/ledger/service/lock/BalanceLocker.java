package com.jblink.ledger.service.lock;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The distributed multi-lock that guards every balance write together with the version check (04
 * §2, CG-1). The service layer owns the policy (keys, timeouts, metrics); an adapter in the {@code
 * queue} package implements it with Redisson.
 */
public interface BalanceLocker {

  /**
   * Acquires every key or none, waiting at most {@code wait}; each lock expires after {@code lease}
   * unless released first.
   *
   * @param keys deduplicated and sorted (see {@link
   *     com.jblink.ledger.service.domain.BalanceLockKeys})
   * @return the held locks, or {@code null} when they were not all acquired in time
   */
  @Nullable Held tryAcquire(List<String> keys, Duration wait, Duration lease)
      throws InterruptedException;

  /** Locks held together. */
  interface Held extends AutoCloseable {

    /**
     * Releases every lock. Never throws: a lock the caller no longer owns (its lease expired) is
     * logged and counted by the implementation, and the version check catches any resulting race.
     */
    @Override
    void close();
  }
}
