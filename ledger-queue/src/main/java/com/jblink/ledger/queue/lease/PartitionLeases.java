package com.jblink.ledger.queue.lease;

import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The partition leases of one worker instance (04 §4, D-4): a Redisson lock {@code
 * ledger:lease:txn:{p}} per partition, taken without a lease time so Redisson's watchdog renews it
 * every {@code lockWatchdogTimeout / 3} while this client is alive, and lets it expire ({@code
 * lockWatchdogTimeout}, 30 s by default) once the instance dies or loses Redis.
 *
 * <p>The locks are owned by this object's random owner id rather than by a thread, so the
 * rebalancer can take a lease that a consumer thread then works under, and release it after that
 * thread stopped. The holder's instance id is kept beside the lock in {@code
 * ledger:lease:txn:{p}:owner} for operators ({@code /actuator/queues}).
 */
public class PartitionLeases {

  public static final String KEY_PREFIX = "ledger:lease:txn:";
  static final String OWNER_SUFFIX = ":owner";

  private static final Logger log = LoggerFactory.getLogger(PartitionLeases.class);

  private final RedissonClient redisson;
  private final String instanceId;
  private final long ownerId;

  public PartitionLeases(RedissonClient redisson, String instanceId) {
    this.redisson = redisson;
    this.instanceId = instanceId;
    this.ownerId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
  }

  /** The lease key of {@code partition}; the hot lane's is {@code ledger:lease:txn:hot}. */
  public static String key(int partition) {
    return partition == com.jblink.ledger.service.domain.Partitions.HOT_LANE
        ? KEY_PREFIX + "hot"
        : KEY_PREFIX + partition;
  }

  /** Takes the lease of {@code partition} if it is free; never waits. */
  public boolean tryAcquire(int partition) {
    boolean acquired = lock(partition).tryLockAsync(ownerId).toCompletableFuture().join();
    if (acquired) {
      owner(redisson, partition).set(instanceId);
    }
    return acquired;
  }

  /** This instance still holds the lease (its watchdog kept renewing it). */
  public boolean isHeld(int partition) {
    return lock(partition).isHeldByThread(ownerId);
  }

  /**
   * Gives the lease back. A lease already lost (expired, perhaps taken by another instance) is
   * logged, never thrown.
   */
  public void release(int partition) {
    try {
      owner(redisson, partition).compareAndSet(instanceId, null);
      lock(partition).unlockAsync(ownerId).toCompletableFuture().join();
    } catch (RuntimeException e) {
      log.warn(
          "partition lease {} was no longer held at release: {}", key(partition), e.toString());
    }
  }

  /** The instance holding {@code partition}'s lease, if it is held. */
  public static Optional<String> holder(RedissonClient redisson, int partition) {
    if (!redisson.getLock(key(partition)).isLocked()) {
      return Optional.empty();
    }
    return Optional.ofNullable(owner(redisson, partition).get());
  }

  private RLock lock(int partition) {
    return redisson.getLock(key(partition));
  }

  private static RBucket<String> owner(RedissonClient redisson, int partition) {
    return redisson.getBucket(key(partition) + OWNER_SUFFIX, StringCodec.INSTANCE);
  }
}
