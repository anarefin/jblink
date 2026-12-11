package com.jblink.ledger.queue.lock;

import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.redisson.RedissonMultiLock;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link BalanceLocker} on Redisson (04 §2, a port of {@code internal/lock/lock.go} in the upstream
 * Go ledger that Jblink re-implements; see 00-index §1): one {@link RedissonMultiLock} over the
 * sorted keys, all or none, acquired with {@code tryLock(wait, lease)}. Because the lease is
 * explicit, Redisson's watchdog does not extend it (the upstream's fixed TTL). Not {@code
 * RedissonRedLock}, which Redisson deprecates.
 */
public class RedissonBalanceLocker implements BalanceLocker {

  static final String RELEASE_LOST_METRIC = "ledger.lock.release.lost.total";

  private static final Logger log = LoggerFactory.getLogger(RedissonBalanceLocker.class);

  private final RedissonClient redisson;
  private final MeterRegistry meters;

  public RedissonBalanceLocker(RedissonClient redisson, MeterRegistry meters) {
    this.redisson = redisson;
    this.meters = meters;
  }

  @Override
  public @Nullable Held tryAcquire(List<String> keys, Duration wait, Duration lease)
      throws InterruptedException {
    List<RLock> locks = keys.stream().sorted().distinct().map(redisson::getLock).toList();
    RedissonMultiLock multiLock = new RedissonMultiLock(locks.toArray(RLock[]::new));
    if (!multiLock.tryLock(wait.toMillis(), lease.toMillis(), TimeUnit.MILLISECONDS)) {
      return null;
    }
    long owner = Thread.currentThread().threadId();
    return () -> release(locks, owner);
  }

  /**
   * Unlocks each lock on its own, so one lost lease never keeps the others held. A lock this caller
   * no longer owns (its lease expired, and perhaps another caller holds it now) is logged and
   * counted; the database version check catches any race that caused.
   */
  private void release(List<RLock> locks, long owner) {
    for (RLock lock : locks) {
      try {
        lock.unlockAsync(owner).toCompletableFuture().join();
      } catch (RuntimeException e) {
        LedgerMetrics.counter(meters, RELEASE_LOST_METRIC).increment();
        log.warn("balance lock {} was no longer held at release (lease expired?)", lock.getName());
      }
    }
  }
}
