package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.QueueLaneResolver;
import com.jblink.ledger.service.SiblingFailurePolicy;
import com.jblink.ledger.service.config.CoalescingProperties;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.BalanceLockKeys;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Coalescing (04 §3.5; Jblink {@code TryRecordQueuedTransactionBatch}): a worker that picks up an
 * eligible leader also applies its QUEUED siblings with it, under one lock of the union of their
 * balances (sorted) and in one database transaction ({@link QueuedBatchWriter}). It fails open:
 * when there is nothing to coalesce, or any batch-level step fails (a stale version, a duplicate
 * reference, the leader's own checks), it returns empty and the caller applies the leader on the
 * single-transaction path, which gives the leader its own ticket 15 outcome. A lock wait that times
 * out is the exception (quirk 5): it throws the single path's {@code GEN_RESOURCE_LOCKED}, so the
 * task waits once per try and the retry policy counts one contention. Off when {@code
 * ledger.transaction.enable-coalescing=false} (D-6), except for a hot-lane job (spec §6), which
 * batches whenever {@code batch-size} is 2 or more.
 *
 * <p>An inflight member becomes an INFLIGHT copy with its ticket 21 timers, as on the single path.
 */
@Component
public class QueuedBatchApplier {

  public static final String BATCH_SIZE_METRIC = "ledger.transaction.batch.size";
  public static final String BATCH_TOTAL_METRIC = "ledger.transaction.batch.total";

  /** The {@code meta_data} key the accept path saves the chosen lane under ({@code normal|hot}). */
  static final String QUEUE_LANE = com.jblink.ledger.service.domain.ServerOwnedFlags.QUEUE_LANE;

  static final String HOT_LANE = "hot";

  private static final Logger log = LoggerFactory.getLogger(QueuedBatchApplier.class);

  private final QueuedBatchReader reader;
  private final QueuedBatchWriter writer;
  private final BalanceLocker locker;
  private final CoalescingProperties properties;
  private final TransactionProperties lockProperties;
  private final ObjectProvider<SiblingFailurePolicy> policy;
  private final MeterRegistry meters;
  private final HotBalanceLocks hotLocks;
  private final ObjectProvider<QueueLaneResolver> lanes;

  public QueuedBatchApplier(
      QueuedBatchReader reader,
      QueuedBatchWriter writer,
      BalanceLocker locker,
      CoalescingProperties properties,
      TransactionProperties lockProperties,
      ObjectProvider<SiblingFailurePolicy> policy,
      ObjectProvider<MeterRegistry> meters,
      HotBalanceLocks hotLocks,
      ObjectProvider<QueueLaneResolver> lanes) {
    this.hotLocks = hotLocks;
    this.lanes = lanes;
    this.reader = reader;
    this.writer = writer;
    this.locker = locker;
    this.properties = properties;
    this.lockProperties = lockProperties;
    this.policy = policy;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  /** Whether {@code parent} may lead (or join) a batch (04 §3.5 step 2). */
  static boolean eligible(TransactionEntity parent) {
    return parent.getStatus() == TransactionStatus.QUEUED
        && parent.getParentTransaction() == null
        && !parent.isAtomic()
        && parent.getScheduledFor() == null
        && parent.getSource() != null
        && parent.getDestination() != null
        && parent.getId() != null
        && parent.getPreciseAmount().signum() > 0;
  }

  /**
   * Whether the job is on the hot lane: taken by the hot-lane worker, or saved there at accept. A
   * saved lane counts only while the hot lane is on, so turning both it and coalescing off stops
   * every batch (D-6).
   */
  static boolean hot(TransactionEntity parent, boolean hotLane, boolean hotLaneEnabled) {
    if (hotLane) {
      return true;
    }
    if (!hotLaneEnabled) {
      return false;
    }
    Map<String, Object> meta = parent.getMetaData();
    return meta != null && HOT_LANE.equals(meta.get(QUEUE_LANE));
  }

  /** Whether a worker tries a batch for this job (spec §6: {@code enabled || hot}). */
  boolean batches(TransactionEntity parent, boolean hotLane) {
    return properties.batchSize() >= 2
        && (properties.enableCoalescing()
            || hot(
                parent,
                hotLane,
                lanes.getIfAvailable(() -> QueueLaneResolver.NORMAL_ONLY).hotLaneEnabled()));
  }

  /**
   * Applies {@code task}'s parent with its siblings.
   *
   * @param hotLane the job came from the hot-pair lane's worker
   * @return the leader's outcome, or empty when the caller must apply it alone
   * @throws ResourceLockedException {@code GEN_RESOURCE_LOCKED} when the batch's locks were not all
   *     acquired within {@code ledger.transaction.lock-wait-timeout}; nothing is written then
   */
  public Optional<TaskOutcome> tryApply(
      TransactionTask task, TransactionEntity parent, boolean hotLane) {
    if (!batches(parent, hotLane) || !eligible(parent)) {
      return Optional.empty();
    }
    QueuedBatchReader.Candidates candidates;
    try {
      candidates = reader.candidates(parent, properties.batchSize() - 1);
    } catch (RuntimeException e) {
      log.warn("coalescing sibling lookup failed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
    if (candidates.siblings().isEmpty()) {
      result("skipped");
      return Optional.empty();
    }

    TreeSet<String> balanceIds = new TreeSet<>();
    balanceIds.add(Objects.requireNonNull(parent.getSource()));
    balanceIds.add(Objects.requireNonNull(parent.getDestination()));
    for (TransactionEntity s : candidates.siblings()) {
      balanceIds.add(Objects.requireNonNull(s.getSource()));
      balanceIds.add(Objects.requireNonNull(s.getDestination()));
    }
    // Jledger 14 (D-114): hot balances are applied one transaction at a time (QueuedBatchWriter).
    if (balanceIds.stream().anyMatch(id -> hotLocks.isHot(id))) {
      result("skipped");
      return Optional.empty();
    }
    List<String> keys = BalanceLockKeys.of(new ArrayList<>(balanceIds));

    BalanceLocker.Held held;
    long started = System.nanoTime();
    try {
      held =
          locker.tryAcquire(keys, lockProperties.lockWaitTimeout(), lockProperties.lockDuration());
    } catch (InterruptedException e) {
      // A cancelled wait is not contention (spec §8): restore the flag and let the single path
      // decide, as before the batch path existed.
      Thread.currentThread().interrupt();
      return failedOpen("lock_interrupted", candidates);
    }
    if (held == null) {
      List<String> leaderKeys =
          BalanceLockKeys.of(
              new ArrayList<>(
                  new TreeSet<>(
                      List.of(
                          Objects.requireNonNull(parent.getSource()),
                          Objects.requireNonNull(parent.getDestination())))));
      if (!leaderKeys.containsAll(keys)) {
        // A sibling's balance was busy, not necessarily the leader's own: the leader alone may
        // still go through, so it is not failed (and its pair is not charged) for another pair.
        return failedOpen("sibling_lock_contention", candidates);
      }
      // Quirk 5: the batch locked only the leader's own balances; no second wait on the single
      // path, the task fails with one lock contention.
      LedgerMetrics.timer(
              meters,
              TransactionApplier.LOCK_WAIT_METRIC,
              "path",
              TransactionApplier.Path.WORKER.tag())
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
      throw locked("lock_contention", candidates, null);
    }
    QueuedBatchWriter.Result written;
    try (held) {
      written =
          writer.write(
              parent,
              task.transactionId(),
              candidates.siblings(),
              policy.getIfAvailable(() -> SiblingFailurePolicy.LEAVE_QUEUED));
    } catch (QueuedBatchWriter.NothingToCoalesce e) {
      result("skipped");
      return Optional.empty();
    } catch (RuntimeException e) {
      log.debug("coalesced batch failed", e);
      return failedOpen(
          e instanceof QueuedBatchWriter.LeaderFailed
              ? "leader_failed"
              : e.getClass().getSimpleName(),
          candidates);
    }

    Transaction leaderCopy = written.leaderCopy();
    if (leaderCopy == null) {
      result("skipped");
      return Optional.of(TaskOutcome.alreadyProcessed());
    }
    for (Transaction copy : written.applied()) {
      LedgerMetrics.counter(
              meters, TransactionServiceImpl.TOTAL_METRIC, "status", copy.status().name())
          .increment();
    }
    for (Map.Entry<Transaction, String> rejected : written.rejected()) {
      LedgerMetrics.counter(
              meters, TransactionServiceImpl.REJECTED_METRIC, "reason", rejected.getValue())
          .increment();
      LedgerMetrics.counter(
              meters,
              TransactionServiceImpl.TOTAL_METRIC,
              "status",
              TransactionStatus.REJECTED.name())
          .increment();
    }
    DistributionSummary.builder(BATCH_SIZE_METRIC)
        .description("transactions applied or rejected in one coalesced batch")
        .register(meters)
        .record(written.size());
    result("success");
    log.info(
        "coalesced batch of {} ({} scope) led by {}",
        written.size(),
        candidates.scope(),
        task.transactionId());
    return Optional.of(TaskOutcome.applied(leaderCopy));
  }

  private ResourceLockedException locked(
      String reason,
      QueuedBatchReader.Candidates candidates,
      @Nullable InterruptedException cause) {
    log.info(
        "coalescing could not lock ({}, {} scope, {} candidates); the task is retried",
        reason,
        candidates.scope(),
        candidates.siblings().size());
    result("failure");
    LedgerMetrics.counter(
            meters,
            TransactionApplier.LOCK_FAILED_METRIC,
            "path",
            TransactionApplier.Path.WORKER.tag())
        .increment();
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, TransactionApplier.LOCK_FAILED_MESSAGE, null, cause);
  }

  private Optional<TaskOutcome> failedOpen(String reason, QueuedBatchReader.Candidates candidates) {
    log.info(
        "coalescing failed open ({}, {} scope, {} candidates); applying the leader alone",
        reason,
        candidates.scope(),
        candidates.siblings().size());
    result("failure");
    return Optional.empty();
  }

  private void result(String result) {
    LedgerMetrics.counter(meters, BATCH_TOTAL_METRIC, "result", result).increment();
  }
}
