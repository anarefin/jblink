package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.lease.LeaseBudget;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.queue.lease.WorkerRegistry;
import com.jblink.ledger.queue.support.ExecutorShutdown;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * This instance's partition workers (04 §4, D-4; ADR 0001). On start it joins the worker registry
 * and, every {@code ledger.queue.worker.rebalance-interval}:
 *
 * <ul>
 *   <li>heartbeats, and sizes its budget at {@code ceil(N / live instances) + 1} leases;
 *   <li>reaps consumers that stopped (lease lost, Redis error), restarting one whose lease it still
 *       holds;
 *   <li>sheds leases above the budget (highest partitions first; the consumer finishes its message,
 *       then the lease is released) so instances that join get their share;
 *   <li>tries each partition in turn, taking free leases up to the budget, and runs exactly one
 *       virtual-thread {@link PartitionConsumer} per lease it holds;
 *   <li>refreshes the {@code ledger.queue.depth} gauge of every partition.
 * </ul>
 *
 * A graceful stop (09 §5) stops taking messages, lets each consumer finish or leave unacknowledged
 * the one in progress, releases the leases and leaves the registry. An instance that dies instead
 * keeps nothing: its watchdog stops, the leases expire and another instance takes them over, and
 * its unacknowledged messages are claimed once idle past the visibility timeout.
 */
public class PartitionWorker implements SmartLifecycle {

  public static final String DEPTH_METRIC = "ledger.queue.depth";

  /** Gauge (jledger 18): entries in the dead-letter stream, refreshed with the depths. */
  public static final String DLQ_SIZE_METRIC = "ledger.queue.dlq.size";

  private static final Logger log = LoggerFactory.getLogger(PartitionWorker.class);

  private final RedissonClient redisson;
  private final QueuedTransactionProcessor processor;
  private final FailurePolicy failures;
  private final QueueProperties properties;
  private final QueueProperties.Worker settings;
  private final String instanceId;
  private final PartitionLeases leases;
  private final WorkerRegistry registry;
  private final MeterRegistry meters;
  private final ObservationRegistry observations;
  private final Map<Integer, Running> consumers = new ConcurrentHashMap<>();
  private final Map<Integer, AtomicLong> depths = new ConcurrentHashMap<>();
  private final AtomicLong dlqSize = new AtomicLong();
  private @Nullable ScheduledExecutorService scheduler;

  private record Running(PartitionConsumer consumer, Thread thread) {}

  public PartitionWorker(
      RedissonClient redisson,
      QueuedTransactionProcessor processor,
      FailurePolicy failures,
      QueueProperties properties,
      String instanceId,
      Clock clock,
      MeterRegistry meters,
      ObservationRegistry observations) {
    this.redisson = redisson;
    this.processor = processor;
    this.failures = failures;
    this.properties = properties;
    this.settings = properties.worker();
    this.instanceId = instanceId;
    this.leases = new PartitionLeases(redisson, instanceId);
    this.registry = new WorkerRegistry(redisson, instanceId, settings.heartbeatTtl(), clock);
    this.meters = meters;
    this.observations = observations;
    for (int p = 1; p <= properties.numberOfQueues(); p++) {
      AtomicLong depth = new AtomicLong();
      depths.put(p, depth);
      Gauge.builder(DEPTH_METRIC, depth, AtomicLong::get)
          .tag("partition", Integer.toString(p))
          .description("entries of the partition stream not yet acknowledged")
          .register(meters);
    }
    Gauge.builder(DLQ_SIZE_METRIC, dlqSize, AtomicLong::get)
        .description("entries in the dead-letter stream " + DeadLetterQueue.STREAM)
        .register(meters);
  }

  public String instanceId() {
    return instanceId;
  }

  /** The partitions this instance runs a consumer for right now. */
  public Set<Integer> heldPartitions() {
    return new TreeSet<>(consumers.keySet());
  }

  @Override
  public synchronized void start() {
    if (scheduler != null) {
      return;
    }
    ScheduledExecutorService s =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("partition-rebalancer-", 0).factory());
    scheduler = s;
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ =
        s.scheduleWithFixedDelay(
            this::rebalance, 0, settings.rebalanceInterval().toMillis(), TimeUnit.MILLISECONDS);
    log.info("partition worker {} started", instanceId);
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
    ExecutorShutdown.shutdown(s, settings.shutdownTimeout());
    List<Integer> held = new ArrayList<>(consumers.keySet());
    consumers.values().forEach(r -> r.consumer().stop());
    long deadline = System.nanoTime() + settings.shutdownTimeout().toNanos();
    for (int p : held) {
      Running running = consumers.remove(p);
      if (running != null) {
        join(running.thread(), deadline);
        leases.release(p);
      }
    }
    try {
      registry.deregister();
    } catch (RuntimeException e) {
      log.warn("partition worker {} could not leave the registry: {}", instanceId, e.toString());
    }
    log.info("partition worker {} stopped and released {} leases", instanceId, held.size());
  }

  @Override
  public synchronized boolean isRunning() {
    return scheduler != null;
  }

  /** One rebalance tick; never throws, so the schedule keeps running through Redis outages. */
  void rebalance() {
    try {
      registry.heartbeat();
      int budget = LeaseBudget.max(properties.numberOfQueues(), registry.live());
      reap();
      shed(budget);
      acquire(budget);
      refreshDepths();
    } catch (RuntimeException e) {
      log.warn("partition worker {} rebalance failed: {}", instanceId, e.toString());
    }
  }

  private void reap() {
    for (var entry : new ArrayList<>(consumers.entrySet())) {
      if (!entry.getValue().thread().isAlive()) {
        consumers.remove(entry.getKey());
        if (leases.isHeld(entry.getKey()) && isRunning()) {
          // The consumer died (a Redis error) but the lease is still ours: run it again.
          launch(entry.getKey());
        }
      }
    }
  }

  private void shed(int budget) {
    List<Integer> held = new ArrayList<>(new TreeSet<>(consumers.keySet()).descendingSet());
    for (int i = 0; i < held.size() - budget; i++) {
      int p = held.get(i);
      Running running = consumers.remove(p);
      if (running != null) {
        running.consumer().stop();
        join(running.thread(), System.nanoTime() + settings.shutdownTimeout().toNanos());
        leases.release(p);
        log.info("partition worker {} shed partition {}", instanceId, p);
      }
    }
  }

  private void acquire(int budget) {
    for (int p = 1; p <= properties.numberOfQueues() && consumers.size() < budget; p++) {
      if (consumers.containsKey(p) || !isRunning()) {
        continue;
      }
      if (leases.tryAcquire(p)) {
        launch(p);
        log.info("partition worker {} took partition {}", instanceId, p);
      }
    }
  }

  private void launch(int partition) {
    PartitionConsumer consumer =
        new PartitionConsumer(
            new PartitionStream(redisson, partition, settings.consumerGroup(), instanceId),
            leases,
            processor,
            failures,
            settings.visibilityTimeout(),
            settings.pollTimeout(),
            meters,
            observations);
    Thread thread = Thread.ofVirtual().name("partition-consumer-" + partition).start(consumer);
    consumers.put(partition, new Running(consumer, thread));
  }

  private void refreshDepths() {
    depths.forEach((p, depth) ->
        depth.set(
            redisson.getStream(com.jblink.ledger.service.domain.Partitions.stream(p)).size()));
    dlqSize.set(DeadLetterQueue.size(redisson));
  }

  private static void join(Thread thread, long deadlineNanos) {
    long wait = deadlineNanos - System.nanoTime();
    if (wait <= 0) {
      return;
    }
    try {
      thread.join(java.time.Duration.ofNanos(wait));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
