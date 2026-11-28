package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.AtomicBatchMarks;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.lock.BalanceLocker;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The worker's side of an atomic bulk batch (03 §11 BK-4, 04 §6; Blnk {@code
 * WithQueuedAtomicBatch}, {@code RejectTransaction}). A queued item of an atomic batch is applied
 * under the batch lock, and refused once the batch is marked failed; a rejected item marks the
 * batch failed before anything is recorded, and then the batch is rolled back. Any other
 * transaction passes straight through.
 */
@Component
public class AtomicBatches {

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
    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(
              List.of(BulkBatches.lock(tenantId, batch.get())),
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
      if (marks.isFailed(tenantId, batch.get())) {
        throw new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, BulkBatches.BATCH_FAILED);
      }
      return apply.get();
    }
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
    rollback.afterRejection(tenantId, pending.batchId(), "transaction rejected", pending.inflight());
  }

  private static Optional<PendingRejection> pending(TransactionEntity row) {
    return batchOf(row.isAtomic(), row.getParentTransaction())
        .map(batch -> new PendingRejection(batch, row.isInflight()));
  }
}
