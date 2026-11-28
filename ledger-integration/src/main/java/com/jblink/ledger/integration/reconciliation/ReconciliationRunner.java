package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.support.ExecutorShutdown;
import com.jblink.ledger.service.ReconciliationRunService;
import com.jblink.ledger.service.config.ReconciliationProperties;
import com.jblink.ledger.service.model.ReconciliationStarted;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Processes reconciliation runs on a bounded executor in the worker role (08 §5.4, 09 §5), a port
 * of Jblink's detached {@code processReconciliation} goroutine.
 *
 * <ul>
 *   <li>A run recorded on this instance starts right after its transaction commits; every {@code
 *       poll-interval} the worker also picks up runs of any tenant still {@code started} or {@code
 *       in_progress}, which is how runs started by an API-only instance, and runs interrupted by a
 *       crash or restart, are (re)started. A resumed run continues after its last checkpoint.
 *   <li>At most {@code workers} runs execute at once per instance; a run that finds no free worker
 *       waits for a later poll. Across instances, the Redisson lock {@code
 *       ledger:{tenant}:lock:reconciliation:{id}} (watchdog-renewed, so a dead holder's lock
 *       expires) keeps a run on one worker.
 *   <li>Each step is tried up to {@code max-retries} times, {@code retry-delay} apart; when every
 *       attempt fails the run is marked {@code failed}.
 * </ul>
 *
 * Logs and metrics carry run ids and outcomes only.
 */
public class ReconciliationRunner implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(ReconciliationRunner.class);

  private final ReconciliationRunService runs;
  private final ReconciliationProperties properties;
  private final RedissonClient redisson;
  private final MeterRegistry meters;
  private final Set<String> active = ConcurrentHashMap.newKeySet();
  private @Nullable ThreadPoolExecutor executor;
  private @Nullable ScheduledExecutorService poller;

  public ReconciliationRunner(
      ReconciliationRunService runs,
      ReconciliationProperties properties,
      RedissonClient redisson,
      MeterRegistry meters) {
    this.runs = runs;
    this.properties = properties;
    this.redisson = redisson;
    this.meters = meters;
  }

  /** Starts a run recorded on this instance as soon as it is committed. */
  @TransactionalEventListener
  public void onStarted(ReconciliationStarted event) {
    submit(event.tenantId(), event.reconciliationId());
  }

  /**
   * Hands the run to a free worker; {@code false} when none is free, the runner is stopped or the
   * run is already executing here.
   */
  public boolean submit(String tenantId, String reconciliationId) {
    ThreadPoolExecutor e = executor;
    String key = tenantId + "/" + reconciliationId;
    if (e == null || !active.add(key)) {
      return false;
    }
    try {
      e.execute(() -> {
        try {
          TenantContext.callAs(
              tenantId,
              () -> {
                runLocked(tenantId, reconciliationId);
                return null;
              });
        } finally {
          active.remove(key);
        }
      });
      return true;
    } catch (RejectedExecutionException full) {
      active.remove(key);
      return false;
    }
  }

  /**
   * Runs (or resumes) one run of the bound tenant to its end on the calling thread, unless another
   * worker holds it.
   */
  public void runLocked(String tenantId, String reconciliationId) {
    RLock lock = redisson.getLock(RedisKeys.reconciliationLock(tenantId, reconciliationId));
    if (!lock.tryLock()) {
      return;
    }
    try {
      run(reconciliationId);
    } finally {
      try {
        lock.unlock();
      } catch (IllegalMonitorStateException lost) {
        log.warn("reconciliation lock already released [reconciliation_id={}]", reconciliationId);
      }
    }
  }

  private void run(String reconciliationId) {
    try {
      if (!retrying(reconciliationId, () -> runs.begin(reconciliationId))) {
        return;
      }
      while (retrying(reconciliationId, () -> runs.processNext(reconciliationId))) {
        if (Thread.currentThread().isInterrupted()) {
          return; // shutting down: the next worker resumes from the checkpoint
        }
      }
      retrying(
          reconciliationId,
          () -> {
            runs.complete(reconciliationId);
            return true;
          });
      meters.counter("ledger.reconciliation.runs", "outcome", "completed").increment();
      log.info("reconciliation completed [reconciliation_id={}]", reconciliationId);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (RuntimeException e) {
      meters.counter("ledger.reconciliation.runs", "outcome", "failed").increment();
      log.error(
          "reconciliation failed [reconciliation_id={}, cause={}]",
          reconciliationId,
          e.getClass().getName());
      try {
        runs.fail(reconciliationId);
      } catch (RuntimeException again) {
        log.error(
            "could not mark reconciliation failed [reconciliation_id={}, cause={}]",
            reconciliationId,
            again.getClass().getName());
      }
    }
  }

  private <T> T retrying(String reconciliationId, Supplier<T> step) throws InterruptedException {
    RuntimeException last = null;
    for (int attempt = 1; attempt <= properties.maxRetries(); attempt++) {
      try {
        return step.get();
      } catch (RuntimeException e) {
        last = e;
        log.warn(
            "reconciliation step failed [reconciliation_id={}, attempt={}, cause={}]",
            reconciliationId,
            attempt,
            e.getClass().getName());
        if (attempt < properties.maxRetries()) {
          Thread.sleep(properties.retryDelay());
        }
      }
    }
    throw java.util.Objects.requireNonNull(last);
  }

  private void poll() {
    try {
      ThreadPoolExecutor e = executor;
      if (e == null) {
        return;
      }
      int free = properties.workers() - e.getActiveCount();
      if (free <= 0) {
        return;
      }
      for (ReconciliationRunService.OpenRun run : runs.openRuns(free + active.size())) {
        submit(run.tenantId(), run.reconciliationId());
      }
    } catch (RuntimeException e) {
      log.warn("reconciliation poll failed: {}", e.getClass().getName());
    }
  }

  @Override
  @SuppressWarnings("FutureReturnValueIgnored")
  public synchronized void start() {
    if (executor != null) {
      return;
    }
    ThreadPoolExecutor e =
        new ThreadPoolExecutor(
            properties.workers(),
            properties.workers(),
            0,
            TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(),
            Thread.ofVirtual().name("reconciliation-", 0).factory());
    e.prestartAllCoreThreads();
    executor = e;
    ScheduledExecutorService p =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("reconciliation-poll-", 0).factory());
    long every = properties.pollInterval().toMillis();
    p.scheduleWithFixedDelay(this::poll, 0, every, TimeUnit.MILLISECONDS);
    poller = p;
  }

  @Override
  public synchronized void stop() {
    ScheduledExecutorService p = poller;
    ThreadPoolExecutor e = executor;
    poller = null;
    executor = null;
    if (p != null) {
      ExecutorShutdown.shutdown(p, Duration.ofSeconds(5));
    }
    if (e != null) {
      ExecutorShutdown.shutdown(e, Duration.ofSeconds(10));
    }
  }

  @Override
  public synchronized boolean isRunning() {
    return executor != null;
  }
}
