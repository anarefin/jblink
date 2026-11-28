package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.AtomicBatchMarks;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.model.BulkResult;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The worker's side of an atomic bulk batch (03 §11 BK-4, 04 §6; Jblink {@code
 * WithQueuedAtomicBatch}, {@code RejectTransaction}). A queued item of an atomic batch is applied
 * under the batch lock, and refused once the batch is marked failed; a rejected item marks the
 * batch failed before anything is recorded, and then the batch is rolled back. Any other
 * transaction passes straight through. Recovery (04 §6) asks {@link #failed} before it replays a
 * stuck row, and rejects the rest of a failed batch instead.
 */
@Component
public class AtomicBatches implements QueuedTransactionRecoveryImpl.AtomicBatchCheck {

  private final AtomicBatchMarks marks;
  private final BalanceLocker locker;
  private final TransactionProperties properties;
  private final QueuedTaskReader reader;
  private final BatchRollback rollback;

  public AtomicBatches(
      AtomicBatchMarks marks,
      BalanceLocker locker,
      TransactionProperties properties,
      QueuedTaskReader reader,
      BatchRollback rollback) {
    this.marks = marks;
    this.locker = locker;
    this.properties = properties;
    this.reader = reader;
    this.rollback = rollback;
  }

  /** The atomic batch {@code queued} is an item of, if any. */
  static Optional<String> batchOf(PreparedTransaction queued) {
    return batchOf(queued.atomic(), queued.parentTransaction());
  }

  private static Optional<String> batchOf(boolean atomic, @Nullable String parentTransaction) {
    return atomic && BulkBatches.isBatch(parentTransaction)
        ? Optional.ofNullable(parentTransaction)
        : Optional.empty();
  }

  /**
   * Runs {@code apply} for the queued {@code parent}: under its batch lock when it is an item of an
   * atomic batch, so the items of a batch land one at a time and none lands after the batch failed.
   *
   * @throws ValidationException {@code TXN_VALIDATION_ERROR} ({@value BulkBatches#BATCH_FAILED})
   *     when the batch already failed; the failure policy rejects the item
   * @throws com.jblink.ledger.common.exception.ResourceLockedException when the batch lock is busy
   */
  public <T> T apply(String tenantId, PreparedTransaction parent, Supplier<T> apply) {
    Optional<String> batch = batchOf(parent);
    if (batch.isEmpty()) {
      return apply.get();
    }
    return guard(
        tenantId,
        batch.get(),
        () -> {
          T applied = apply.get();
          reportIfLanded(tenantId, batch.get(), parent.transactionId(), parent.inflight());
          return applied;
        });
  }

  /**
   * BK-6 (Jblink {@code reportLandedQueuedAtomicBatch}): counts queued row {@code task} (none:
   * {@code null}) of a tracked async batch as landed and, when it was the last one, reports the
   * batch {@code applied} (or {@code inflight}) once. A failed batch is reported by its rollback
   * instead.
   */
  void reportIfLanded(String tenantId, String batchId, @Nullable String task, boolean inflight) {
    OptionalInt size = marks.landed(tenantId, batchId, task);
    if (size.isPresent()) {
      rollback.publish(
          batchId, inflight ? BulkResult.INFLIGHT : BulkResult.APPLIED, size.getAsInt(), null);
    }
  }

  /**
   * Runs {@code apply} under the lock of atomic batch {@code batchId}, unless the batch already
   * failed. Every item of an atomic batch lands through here: queued ones in the worker, and sync
   * ones (and the queueing of queued ones) in the bulk request.
   *
   * @throws ValidationException {@code TXN_VALIDATION_ERROR} ({@value BulkBatches#BATCH_FAILED})
   * @throws com.jblink.ledger.common.exception.ResourceLockedException when the batch lock is busy
   */
  public <T> T guard(String tenantId, String batchId, Supplier<T> apply) {
    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(
              List.of(BulkBatches.lock(tenantId, batchId)),
              properties.lockWaitTimeout(),
              properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw BatchRollback.locked(e);
    }
    if (held == null) {
      throw BatchRollback.locked(null);
    }
    try (held) {
      if (marks.isFailed(tenantId, batchId)) {
        throw new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, BulkBatches.BATCH_FAILED);
      }
      return apply.get();
    }
  }

  /**
   * Whether the stuck QUEUED row {@code transactionId} of the bound tenant is an item of an atomic
   * batch that already failed (ticket 17's recovery hook).
   */
  @Override
  public boolean failed(String transactionId) {
    String tenant = TenantContext.current().orElse("");
    if (tenant.isEmpty()) {
      return false;
    }
    return reader
        .load(transactionId)
        .map(QueuedTaskReader.QueuedWork::parent)
        .flatMap(AtomicBatches::pending)
        .map(p -> marks.isFailed(tenant, p.batchId()))
        .orElse(false);
  }

  /** A rejection about to be written for the queued row {@code parentTransactionId}. */
  public record PendingRejection(String batchId, boolean inflight) {}

  /**
   * Before the rejection of the queued row {@code parentTransactionId} is written: marks its atomic
   * batch failed, so no other item is applied after it.
   *
   * @throws RuntimeException when the mark is not saved; nothing may be rejected yet
   */
  public Optional<PendingRejection> beforeRejection(String tenantId, String parentTransactionId) {
    Optional<PendingRejection> pending =
        reader
            .load(parentTransactionId)
            .map(QueuedTaskReader.QueuedWork::parent)
            .flatMap(AtomicBatches::pending);
    pending.ifPresent(p -> marks.markFailed(tenantId, p.batchId()));
    return pending;
  }

  /** After the rejection is written: rolls the batch back (once) and reports it. */
  public void afterRejection(String tenantId, PendingRejection pending) {
    rollback.afterRejection(
        tenantId, pending.batchId(), "transaction rejected", pending.inflight());
  }

  private static Optional<PendingRejection> pending(TransactionEntity row) {
    return batchOf(row.isAtomic(), row.getParentTransaction())
        .map(batch -> new PendingRejection(batch, row.isInflight()));
  }
}
