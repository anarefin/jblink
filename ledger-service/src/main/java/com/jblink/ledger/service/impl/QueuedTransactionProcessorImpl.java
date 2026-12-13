package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.Optional;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Applies one queued task (04 §3.3; 03 §2, §4; CG-2; Jblink {@code ProcessQueuedTransaction}):
 *
 * <ol>
 *   <li>re-reads the parent from Postgres; a terminal child means the task is already processed;
 *   <li>builds the queue copy from the stored parent: the task's copy id, reference {@code
 *       <ref>_q}, status mapped by {@link QueueCopies#workerStatus};
 *   <li>applies it through {@link TransactionApplier} on the worker path: sorted multi-lock,
 *       reference check, currency, precision and funds checks, version-checked balance update.
 * </ol>
 *
 * A copy whose reference is already used is a task already processed. Every other failure is
 * returned, with nothing committed, for the consumer's failure policy. Not {@code @Transactional},
 * so the lock outlives each commit, as on the sync path.
 */
@Service
public class QueuedTransactionProcessorImpl implements QueuedTransactionProcessor {

  static final String ZERO_AMOUNT = "zero amount";

  private final QueuedTaskReader reader;
  private final TransactionApplier applier;
  private final RefundTargets refunds;
  private final AtomicBatches atomicBatches;
  private final MeterRegistry meters;
  private final QueuedBatchApplier batches;

  public QueuedTransactionProcessorImpl(
      QueuedTaskReader reader,
      TransactionApplier applier,
      RefundTargets refunds,
      ObjectProvider<MeterRegistry> meters,
      QueuedBatchApplier batches,
      AtomicBatches atomicBatches) {
    this.reader = reader;
    this.applier = applier;
    this.refunds = refunds;
    this.batches = batches;
    this.atomicBatches = atomicBatches;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public TaskOutcome process(TransactionTask task) {
    return processBound(task, false);
  }

  @Override
  public TaskOutcome process(TransactionTask task, boolean hotLane) {
    return processBound(task, hotLane);
  }

  private TaskOutcome processBound(TransactionTask task, boolean hotLane) {
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, task.transactionId());
    try {
      Optional<QueuedTaskReader.QueuedWork> work = reader.load(task.parentTransactionId());
      if (work.isEmpty()) {
        return TaskOutcome.failed(
            new NotFoundException(
                ErrorCode.TXN_NOT_FOUND,
                "transaction %s not found".formatted(task.parentTransactionId())));
      }
      if (work.get().processed()) {
        return TaskOutcome.alreadyProcessed();
      }
      PreparedTransaction parent = TransactionRows.toPrepared(work.get().parent());
      if (parent.status() != TransactionStatus.QUEUED
          && parent.status() != TransactionStatus.SCHEDULED) {
        return TaskOutcome.failed(
            new ValidationException(
                ErrorCode.TXN_VALIDATION_ERROR,
                "transaction %s is %s, not queued"
                    .formatted(parent.transactionId(), parent.status())));
      }
      if (parent.preciseAmount().signum() == 0) {
        // 03 §4 step 11: a validation failure, so the failure policy rejects it.
        return TaskOutcome.failed(
            new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, ZERO_AMOUNT));
      }
      // 03 §8 (ticket 22): a refund queued behind a still-QUEUED original waits for it.
      Optional<RuntimeException> waiting = refunds.waitingFor(parent);
      if (waiting.isPresent()) {
        return TaskOutcome.failed(waiting.get());
      }
      // 04 §3.5 (ticket 19): with its siblings when it can; else, or on any batch failure but a
      // lock timeout (thrown as the single path's lock contention; quirk 5), alone.
      Optional<TaskOutcome> batched = batches.tryApply(task, work.get().parent(), hotLane);
      if (batched.isPresent()) {
        if (batched.get().kind() == TaskOutcome.Kind.APPLIED) {
          LedgerMetrics.counter(
                  meters,
                  TransactionServiceImpl.TOTAL_METRIC,
                  "status",
                  TransactionStatus.APPLIED.name())
              .increment();
        }
        return batched.get();
      }
      PreparedTransaction copy = QueueCopies.applied(parent, task.transactionId());
      // 03 §11 BK-4 (ticket 23): an item of an atomic batch lands under the batch lock, and is
      // refused once its batch has failed.
      Transaction applied =
          atomicBatches.apply(parent, () -> applier.apply(copy, TransactionApplier.Path.WORKER));
      LedgerMetrics.counter(
              meters, TransactionServiceImpl.TOTAL_METRIC, "status", applied.status().name())
          .increment();
      return TaskOutcome.applied(applied);
    } catch (ConflictException e) {
      if (e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
        return TaskOutcome.alreadyProcessed();
      }
      return TaskOutcome.failed(e);
    } catch (RuntimeException e) {
      // Counted as a rejection only when the failure policy rejects it.
      return TaskOutcome.failed(e);
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }
}
