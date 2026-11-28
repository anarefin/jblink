package com.jblink.ledger.queue.scheduler;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * A periodic job that runs on one worker instance at a time (04 §2: leader election by a Redisson
 * lock). Every {@code interval} (first run after one interval, as Blnk's ticker), each instance
 * tries {@code ledger:lock:job:<name>} without waiting; the winner runs the job and releases the
 * lock. The lock has Redisson's watchdog, so a long run keeps it and a dead instance loses it.
 */
public class LeaderElectedJob implements SmartLifecycle {

  public static final String LOCK_PREFIX = "ledger:lock:job:";

  private static final Logger log = LoggerFactory.getLogger(LeaderElectedJob.class);

  private final RedissonClient redisson;
  private final String name;
  private final Duration interval;
  private final Runnable job;
  private @Nullable ScheduledExecutorService scheduler;

  public LeaderElectedJob(RedissonClient redisson, String name, Duration interval, Runnable job) {
    this.redisson = redisson;
    this.name = name;
    this.interval = interval;
    this.job = job;
  }

  /**
   * One tick: runs the job if this instance wins the lock. Never throws, so the schedule survives
   * failures.
   *
   * @return whether this instance ran the job
   */
  public boolean tick() {
    try {
      RLock lock = redisson.getLock(LOCK_PREFIX + name);
      if (!lock.tryLock(0, TimeUnit.MILLISECONDS)) {
        return false;
      }
      try {
        job.run();
        return true;
      } finally {
        try {
          if (lock.isHeldByCurrentThread()) {
            lock.unlock();
          }
        } catch (RuntimeException e) {
          log.debug("job {} lock already released: {}", name, e.toString());
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (RuntimeException e) {
      log.warn("job {} failed: {}", name, e.toString());
    }
    return false;
  }

  @Override
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService s =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("job-" + name + "-", 0).factory());
    scheduler = s;
    long every = interval.toMillis();
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ = s.scheduleWithFixedDelay(this::tick, every, every, TimeUnit.MILLISECONDS);
    log.info("job {} scheduled every {}", name, interval);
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
      if (!s.awaitTermination(10, TimeUnit.SECONDS)) {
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
