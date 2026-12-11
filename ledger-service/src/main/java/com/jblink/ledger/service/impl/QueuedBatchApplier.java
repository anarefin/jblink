package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.PreTransactionHooks;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Coalescing (04 §3.5; Jblink {@code TryRecordQueuedTransactionBatch}): a worker that picks up an
 * eligible leader also applies its QUEUED siblings with it, under one lock of the union of their
 * balances (sorted) and in one database transaction ({@link QueuedBatchWriter}). It fails open:
 * when there is nothing to coalesce, or any batch-level step fails (locks, a stale version, a
 * duplicate reference, the leader's own checks), it returns empty and the caller applies the leader
 * on the single-transaction path, which gives the leader its own ticket 15 outcome. Off when {@code
 * ledger.transaction.enable-coalescing=false} (D-6).
 *
 * <p>An inflight member becomes an INFLIGHT copy with its ticket 21 timers, as on the single path.
 */
@Component
public class QueuedBatchApplier {

  public static final String BATCH_SIZE_METRIC = "ledger.transaction.batch.size";
  public static final String BATCH_TOTAL_METRIC = "ledger.transaction.batch.total";

  private static final Logger log = LoggerFactory.getLogger(QueuedBatchApplier.class);

  private final QueuedBatchReader reader;
  private final QueuedBatchWriter writer;
  private final BalanceLocker locker;
  private final CoalescingProperties properties;
  private final TransactionProperties lockProperties;
  private final ObjectProvider<SiblingFailurePolicy> policy;
  private final MeterRegistry meters;
  private final PreTransactionHooks preHooks;
  private final HotBalanceLocks hotLocks;

  public QueuedBatchApplier(
      QueuedBatchReader reader,
      QueuedBatchWriter writer,
      BalanceLocker locker,
      CoalescingProperties properties,
      TransactionProperties lockProperties,
      ObjectProvider<SiblingFailurePolicy> policy,
      ObjectProvider<MeterRegistry> meters,
      PreTransactionHooks preHooks,
      HotBalanceLocks hotLocks) {
    this.hotLocks = hotLocks;
    this.preHooks = preHooks;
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
   * Applies {@code task}'s parent with its siblings, bound to the task's tenant.
   *
   * @return the leader's outcome, or empty when the caller must apply it alone
   */
  public Optional<TaskOutcome> tryApply(TransactionTask task, TransactionEntity parent) {
    if (!properties.coalesces() || !eligible(parent)) {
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
    if (balanceIds.stream().anyMatch(id -> hotLocks.isHot(task.tenantId(), id))) {
      result("skipped");
      return Optional.empty();
    }
    List<String> keys = BalanceLockKeys.of(task.tenantId(), new ArrayList<>(balanceIds));

    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(keys, lockProperties.lockWaitTimeout(), lockProperties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return failedOpen("lock_interrupted", candidates);
    }
    if (held == null) {
      return failedOpen("lock_contention", candidates);
    }
    QueuedBatchWriter.Result written;
    try (held) {
      // Ticket 27 (D-12): each transaction of the batch queues its pre-transaction hooks.
      preHooks(task.tenantId(), parent, task.transactionId(), candidates.siblings());
      written =
          writer.write(
              task.tenantId(),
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
        .tags(LedgerMetrics.withTenant())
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

  /**
   * The leader's queue copy and each sibling's parent row, as the batch is about to apply them (a
   * sibling's copy id is only drawn by the writer).
   */
  private void preHooks(
      String tenantId,
      TransactionEntity parent,
      String leaderCopyId,
      List<TransactionEntity> siblings) {
    preHooks.beforeExecution(
        tenantId,
        TransactionRows.toModel(
            TransactionRows.toEntity(
                QueueCopies.applied(TransactionRows.toPrepared(parent), leaderCopyId)),
            false));
    for (TransactionEntity sibling : siblings) {
      preHooks.beforeExecution(tenantId, TransactionRows.toModel(sibling, false));
    }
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
