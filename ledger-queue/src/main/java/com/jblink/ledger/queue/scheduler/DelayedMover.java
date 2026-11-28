package com.jblink.ledger.queue.scheduler;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Moves due entries of one {@link DelayedQueue} to their streams (04 §3.1, §5; ADR 0001), every
 * {@code ledger.queue.delayed.move-interval} (500 ms). Leader-elected: each tick first takes the
 * Redisson lock {@code ledger:lock:delayed-mover:<name>} without waiting, with a lease of {@code
 * leader-lease}, so with several worker instances only one moves at a time. The move script is
 * atomic on its own, so even overlapping ticks never move an entry twice.
 *
 * <p>Every instance, leader or not, refreshes {@code ledger.queue.depth{partition=<name>}} (the
 * ZSET size) and {@code ledger.queue.delayed.lag{queue=<name>}}: now minus the earliest due time
 * still waiting, in seconds, 0 when nothing is overdue (09 §2).
 *
 * <p>Reusable for any delayed action: construct one per ZSET with its own name.
 */
public class DelayedMover implements SmartLifecycle {

  public static final String DEPTH_METRIC = "ledger.queue.depth";
  public static final String LAG_METRIC = "ledger.queue.delayed.lag";
  public static final String LOCK_PREFIX = "ledger:lock:delayed-mover:";

  private static final Logger log = LoggerFactory.getLogger(DelayedMover.class);

  /** Stop repeating full batches in one tick before the leader lease could run out. */
  private static final int MAX_BATCHES_PER_TICK = 100;

  private final RedissonClient redisson;
  private final DelayedQueue queue;
  private final String name;
  private final DelayedQueueProperties properties;
  private final Clock clock;
  private final AtomicLong depth = new AtomicLong();
  private final AtomicLong lagMillis = new AtomicLong();
  private @Nullable ScheduledExecutorService scheduler;

  /**
   * @param name the metric tag and lock suffix of this ZSET, {@code delayed} for {@code
   *     ledger:q:delayed}
   */
  public DelayedMover(
      RedissonClient redisson,
      DelayedQueue queue,
      String name,
      DelayedQueueProperties properties,
      Clock clock,
      MeterRegistry meters) {
    this.redisson = redisson;
    this.queue = queue;
    this.name = name;
    this.properties = properties;
    this.clock = clock;
    Gauge.builder(DEPTH_METRIC, depth, AtomicLong::get)
        .tag("partition", name)
        .description("entries waiting in the delay ZSET")
        .register(meters);
    Gauge.builder(LAG_METRIC, lagMillis, l -> l.get() / 1000.0)
        .tag("queue", name)
        .baseUnit("seconds")
        .description("now minus the earliest due time still waiting in the delay ZSET")
        .register(meters);
  }

  /**
   * One tick: if this instance wins the leader lock, moves every entry due now (in batches), then
   * refreshes the metrics. Never throws, so the schedule survives Redis outages.
   *
   * @return entries moved to their streams by this tick
   */
  public int tick() {
    int moved = 0;
    try {
      RLock lock = redisson.getLock(LOCK_PREFIX + name);
      if (lock.tryLock(0, properties.leaderLease().toMillis(), TimeUnit.MILLISECONDS)) {
        try {
          moved = moveDue();
        } finally {
          unlock(lock);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (RuntimeException e) {
      log.warn("delay mover {} tick failed: {}", name, e.toString());
    }
    refreshMetrics();
    return moved;
  }

  private int moveDue() {
    int moved = 0;
    for (int i = 0; i < MAX_BATCHES_PER_TICK; i++) {
      DelayedQueue.Moved batch = queue.moveDue(clock.instant(), properties.batchSize());
      moved += batch.moved();
      if (batch.malformed() > 0) {
        log.warn(
            "delay mover {} set aside {} malformed entries on {}",
            name,
            batch.malformed(),
            queue.key() + DelayedQueue.MALFORMED_SUFFIX);
      }
      if (batch.total() < properties.batchSize()) {
        break;
      }
    }
    return moved;
  }

  /** Refreshes the depth and lag gauges from Redis; never throws. */
  public void refreshMetrics() {
    try {
      depth.set(queue.size());
      Instant now = clock.instant();
      lagMillis.set(
          queue
              .earliestDue()
              .filter(due -> !due.isAfter(now))
              .map(due -> now.toEpochMilli() - due.toEpochMilli())
              .orElse(0L));
    } catch (RuntimeException e) {
      log.debug("delay mover {} could not refresh metrics: {}", name, e.toString());
    }
  }

  private void unlock(RLock lock) {
    try {
      if (lock.isHeldByCurrentThread()) {
        lock.unlock();
      }
    } catch (RuntimeException e) {
      // The lease ran out mid-tick; the lock already expired.
      log.debug("delay mover {} lock already released: {}", name, e.toString());
    }
  }

  @Override
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService s =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("delay-mover-" + name + "-", 0).factory());
    scheduler = s;
    long every = properties.moveInterval().toMillis();
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ = s.scheduleWithFixedDelay(this::tick, 0, every, TimeUnit.MILLISECONDS);
    log.info("delay mover {} started on {}", name, queue.key());
  }

  @Override
  public void stop() {
    ScheduledExecutorService s;
    synchronized (this) {
      s = scheduler;
      scheduler = null;
    }
    if (s == null) {
      return;
    }
    s.shutdown();
    try {
      if (!s.awaitTermination(properties.leaderLease().toMillis(), TimeUnit.MILLISECONDS)) {
        s.shutdownNow();
      }
    } catch (InterruptedException e) {
      s.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public synchronized boolean isRunning() {
    return scheduler != null;
  }
}
