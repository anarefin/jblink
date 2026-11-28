package com.jblink.ledger.queue.outbox;

import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.outbox.OutboxRelay;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Runs the outbox relay on this instance (04 §8): a poll every {@code ledger.outbox.poll-interval}
 * and a retention purge every {@code ledger.outbox.purge-interval}. Every instance may poll at
 * once: claims use {@code FOR UPDATE SKIP LOCKED}, so relays never share an event, and no leader is
 * needed. A poll that throws (database down) is logged and the next one runs on schedule.
 */
public class OutboxRelayRunner implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelayRunner.class);

  private final OutboxRelay relay;
  private final OutboxProperties properties;
  private @Nullable ScheduledExecutorService scheduler;

  public OutboxRelayRunner(OutboxRelay relay, OutboxProperties properties) {
    this.relay = relay;
    this.properties = properties;
  }

  @Override
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService s =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("outbox-relay-", 0).factory());
    schedule(s, properties.pollInterval(), this::poll);
    schedule(s, properties.purgeInterval(), this::purge);
    scheduler = s;
  }

  @Override
  public synchronized void stop() {
    ScheduledExecutorService s = scheduler;
    scheduler = null;
    if (s == null) {
      return;
    }
    s.shutdown();
    try {
      if (!s.awaitTermination(properties.lease().toMillis(), TimeUnit.MILLISECONDS)) {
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

  private void poll() {
    try {
      // Drain a backlog without waiting a full interval between full batches.
      while (relay.relayOnce() >= properties.batchSize() && isRunning()) {
        // keep going
      }
    } catch (RuntimeException e) {
      log.warn("outbox relay poll failed: {}", e.toString());
    }
  }

  private void purge() {
    try {
      int purged = relay.purge();
      if (purged > 0) {
        log.info("purged {} completed outbox events", purged);
      }
    } catch (RuntimeException e) {
      log.warn("outbox purge failed: {}", e.toString());
    }
  }

  // The tasks catch everything themselves, so the futures carry nothing worth checking.
  @SuppressWarnings("FutureReturnValueIgnored")
  private static void schedule(ScheduledExecutorService s, Duration every, Runnable task) {
    s.scheduleWithFixedDelay(task, every.toMillis(), every.toMillis(), TimeUnit.MILLISECONDS);
  }
}
