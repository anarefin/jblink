package com.jblink.ledger.queue.hotlane;

import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.PartitionConsumer;
import com.jblink.ledger.queue.consumer.PartitionStream;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.domain.Partitions;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * The hot-pair lane's one consumer cluster-wide (04 §3.6, D-4): every worker instance competes for
 * the lease {@code ledger:lease:txn:hot} (watchdog-renewed, as the partition leases), and the
 * holder runs a {@link PartitionConsumer} over {@code ledger:q:txn:hot} as pseudo-partition {@link
 * Partitions#HOT_LANE}: one message at a time, ack after commit, the same failure policy, retry
 * stream ({@code ledger:q:txn:hot:retry}) and dead-letter path. The depth is the {@code
 * ledger.queue.depth{partition=hot}} gauge. On only while the hot lane is enabled.
 */
public class HotLaneWorker implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(HotLaneWorker.class);

  private final RedissonClient redisson;
  private final QueuedTransactionProcessor processor;
  private final FailurePolicy failures;
  private final QueueProperties.Worker settings;
  private final HotLaneProperties hotLane;
  private final String instanceId;
  private final PartitionLeases leases;
  private final MeterRegistry meters;
  private final ObservationRegistry observations;
  private final AtomicLong depth = new AtomicLong();
  private @Nullable ScheduledExecutorService scheduler;
  private @Nullable PartitionConsumer consumer;
  private @Nullable Thread thread;

  public HotLaneWorker(
      RedissonClient redisson,
      QueuedTransactionProcessor processor,
      FailurePolicy failures,
      QueueProperties queue,
      HotLaneProperties hotLane,
      String instanceId,
      MeterRegistry meters,
      ObservationRegistry observations) {
    this.redisson = redisson;
    this.processor = processor;
    this.failures = failures;
    this.settings = queue.worker();
    this.hotLane = hotLane;
    this.instanceId = instanceId;
    this.leases = new PartitionLeases(redisson, instanceId);
    this.meters = meters;
    this.observations = observations;
    Gauge.builder(
            com.jblink.ledger.queue.consumer.PartitionWorker.DEPTH_METRIC, depth, AtomicLong::get)
        .tag("partition", "hot")
        .description("entries of the hot-pair lane not yet acknowledged")
        .register(meters);
  }

  /** Whether this instance runs the hot lane's consumer right now. */
  public synchronized boolean holdsLane() {
    return thread != null && thread.isAlive();
  }

  @Override
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService s =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("hot-lane-rebalancer-", 0).factory());
    scheduler = s;
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ =
        s.scheduleWithFixedDelay(
            this::tick, 0, settings.rebalanceInterval().toMillis(), TimeUnit.MILLISECONDS);
  }

  @Override
  public void stop() {
    ScheduledExecutorService s;
    PartitionConsumer c;
    Thread t;
    synchronized (this) {
      s = scheduler;
      scheduler = null;
      c = consumer;
      t = thread;
      consumer = null;
      thread = null;
    }
    if (s == null) {
      return;
    }
    s.shutdownNow();
    if (c != null && t != null) {
      c.stop();
      try {
        t.join(settings.shutdownTimeout());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      leases.release(Partitions.HOT_LANE);
    }
  }

  @Override
  public synchronized boolean isRunning() {
    return scheduler != null;
  }

  /** Takes the lease when free, restarts a consumer that died; never throws. */
  synchronized void tick() {
    try {
      if (scheduler == null) {
        return;
      }
      if (thread == null || !thread.isAlive()) {
        boolean held = leases.isHeld(Partitions.HOT_LANE) || leases.tryAcquire(Partitions.HOT_LANE);
        if (held) {
          launch();
        }
      }
      depth.set(redisson.getStream(hotLane.queueName(), StringCodec.INSTANCE).size());
    } catch (RuntimeException e) {
      log.warn("hot lane worker {} tick failed: {}", instanceId, e.toString());
    }
  }

  private void launch() {
    PartitionConsumer c =
        new PartitionConsumer(
            new PartitionStream(
                redisson,
                Partitions.HOT_LANE,
                hotLane.queueName(),
                settings.consumerGroup(),
                instanceId),
            leases,
            // Spec §6: a hot-lane job batches with its siblings even with coalescing off.
            task -> processor.process(task, true),
            failures,
            settings.visibilityTimeout(),
            settings.pollTimeout(),
            meters,
            observations);
    consumer = c;
    thread = Thread.ofVirtual().name("hot-lane-consumer").start(c);
    log.info("hot lane worker {} took the hot lane", instanceId);
  }
}
