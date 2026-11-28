package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.RefundService;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.Refunds;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * {@code POST /refund-transaction/{id}} (03 §8; Blnk {@code RefundTransactionWithOptions}, {@code
 * ProcessRefundsInBatches}). Not {@code @Transactional}: each unit is refunded under its refund
 * lock {@code refund:{tenant}:{txnId}} (04 §2), which is held across the check that it is not
 * refunded yet and the commit of the refund, so concurrent refunds move the money back once. The
 * refund itself goes through the normal flow: {@link TransactionApplier} (balance locks, currency,
 * precision, version checks) with {@code skip_queue}, else {@link QueuedTransactionWriter} (QUEUED
 * row plus ENQUEUE event).
 *
 * <p>A still-QUEUED original is refunded by a queued refund, whatever {@code skip_queue} says,
 * partitioned by the original's source so the worker meets it after the original (CG-4); the worker
 * holds it back until the original is applied ({@link RefundTargets#waitingFor}).
 */
@Service
public class RefundServiceImpl implements RefundService {

  static final String REFUND_METRIC = "ledger.refund.total";
  static final String DRY_RUN_UNSUPPORTED = "dry_run is not supported for refunds yet";

  private final RefundTargets targets;
  private final TransactionPreparer preparer;
  private final TransactionApplier applier;
  private final QueuedTransactionWriter queuedWriter;
  private final BalanceLocker locker;
  private final TransactionProperties properties;
  private final IdGenerator ids;
  private final Clock clock;
  private final MeterRegistry meters;

  public RefundServiceImpl(
      RefundTargets targets,
      TransactionPreparer preparer,
      TransactionApplier applier,
      QueuedTransactionWriter queuedWriter,
      BalanceLocker locker,
      TransactionProperties properties,
      IdGenerator ids,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    this.targets = targets;
    this.preparer = preparer;
    this.applier = applier;
    this.queuedWriter = queuedWriter;
    this.locker = locker;
    this.properties = properties;
    this.ids = ids;
    this.clock = clock;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public Transaction refund(RefundRequest request) {
    String tenant = tenant();
    if (request.dryRun()) {
      // Ticket 25 (03 §10) previews the reversal here; never refund for real on a dry run.
      throw new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, DRY_RUN_UNSUPPORTED);
    }
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, request.transactionId());
    try {
      RefundTargets.Targets found = targets.resolve(request.transactionId());
      if (!found.parent()) {
        return refundUnit(tenant, found.units().getFirst(), request, request.transactionId());
      }
      List<Transaction> refunded = new ArrayList<>();
      List<LedgerException> failures = new ArrayList<>();
      for (String leg : found.units()) {
        try {
          refunded.add(refundUnit(tenant, leg, request, leg));
        } catch (LedgerException e) {
          failures.add(e);
        }
      }
      return Refunds.settle(request.transactionId(), refunded, failures);
    } catch (LedgerException e) {
      LedgerMetrics.counter(
              meters, TransactionServiceImpl.REJECTED_METRIC, "reason", e.code().name())
          .increment();
      throw e;
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }

  /** One unit under its refund lock; {@code shownId} names it in {@code TXN_ALREADY_REFUNDED}. */
  private Transaction refundUnit(
      String tenant, String unitId, RefundRequest request, String shownId) {
    try (BalanceLocker.Held lock = acquire(Refunds.lock(tenant, unitId))) {
      RefundTargets.Unit unit = targets.unit(unitId);
      TransactionEntity reversed = unit.effective();
      boolean pending = unit.pending();
      if (pending
          ? reversed.getStatus() != TransactionStatus.QUEUED || reversed.isInflight()
          : !Refunds.refundable(reversed.getStatus())) {
        throw Refunds.invalidStatus(reversed.getTransactionId(), reversed.getStatus());
      }
      if (targets.refunded(unit)) {
        throw Refunds.alreadyRefunded(shownId);
      }
      boolean sync = request.skipQueue() && !pending;
      NewTransaction refund =
          Refunds.of(
              TransactionRows.toModel(reversed, false),
              request.description(),
              request.metaData(),
              sync);
      TransactionStatus status =
          sync
              ? (refund.inflight() ? TransactionStatus.INFLIGHT : TransactionStatus.APPLIED)
              : TransactionStatus.QUEUED;
      PreparedTransaction row =
          childOf(preparer.prepare(refund, status), reversed.getTransactionId());
      Transaction written;
      try {
        written =
            sync
                ? applier.apply(tenant, row, TransactionApplier.Path.SYNC)
                : enqueue(
                    tenant,
                    row,
                    pending ? Objects.requireNonNull(reversed.getSource()) : row.source());
      } catch (ConflictException e) {
        if (e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
          throw Refunds.alreadyRefunded(shownId);
        }
        throw e;
      }
      LedgerMetrics.counter(meters, REFUND_METRIC, "path", sync ? "direct" : "queued").increment();
      LedgerMetrics.counter(
              meters, TransactionServiceImpl.TOTAL_METRIC, "status", written.status().name())
          .increment();
      return written;
    }
  }

  /** The QUEUED refund and its ENQUEUE event, partitioned by {@code partitionBalanceId}. */
  private Transaction enqueue(String tenant, PreparedTransaction row, String partitionBalanceId) {
    PreparedTransaction parent = QueueCopies.markedAsQueuedParent(row);
    TransactionTask task =
        new TransactionTask(
            tenant,
            ids.next("txn"),
            parent.transactionId(),
            clock.instant(),
            0,
            QueuedTransactionAcceptor.traceparent());
    return queuedWriter.persistBehind(parent, task, partitionBalanceId);
  }

  private static PreparedTransaction childOf(PreparedTransaction t, String parentTransaction) {
    return new PreparedTransaction(
        t.transactionId(),
        parentTransaction,
        t.reference(),
        t.amount(),
        t.preciseAmount(),
        t.precision(),
        t.currency(),
        t.description(),
        t.source(),
        t.destination(),
        t.allowOverdraft(),
        t.overdraftLimit(),
        t.inflight(),
        t.atomic(),
        t.skipQueue(),
        t.status(),
        t.hash(),
        t.createdAt(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        t.metaData());
  }

  private BalanceLocker.Held acquire(String key) {
    long started = System.nanoTime();
    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(List.of(key), properties.lockWaitTimeout(), properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw locked(e);
    } finally {
      LedgerMetrics.timer(meters, TransactionApplier.LOCK_WAIT_METRIC, "path", "refund")
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
    }
    if (held == null) {
      throw locked(null);
    }
    return held;
  }

  private ResourceLockedException locked(@Nullable InterruptedException cause) {
    LedgerMetrics.counter(meters, TransactionApplier.LOCK_FAILED_METRIC, "path", "refund")
        .increment();
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, TransactionApplier.LOCK_FAILED_MESSAGE, null, cause);
  }

  private static String tenant() {
    return TenantContext.current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }
}
