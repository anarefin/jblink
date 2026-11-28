package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.service.model.Transaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.concurrent.TimeUnit;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * {@code POST /transactions} (03 §3). Deliberately not {@code @Transactional}: indicator creation
 * runs in its own transactions before the lock, and the balance write in its own transaction inside
 * the lock ({@link TransactionApplier}), so a commit never happens after the lock is released.
 */
@Service
public class TransactionServiceImpl implements TransactionService {

  static final String TOTAL_METRIC = "ledger.transaction.total";
  static final String REJECTED_METRIC = "ledger.transaction.rejected.total";
  static final String DURATION_METRIC = "ledger.transaction.duration";
  static final String MDC_TRANSACTION_ID = "transaction_id";

  private final TransactionPreparer preparer;
  private final IndicatorResolver indicators;
  private final TransactionApplier applier;
  private final QueuedTransactionAcceptor queued;
  private final MeterRegistry meters;

  public TransactionServiceImpl(
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      TransactionApplier applier,
      QueuedTransactionAcceptor queued,
      ObjectProvider<MeterRegistry> meters) {
    this.preparer = preparer;
    this.indicators = indicators;
    this.applier = applier;
    this.queued = queued;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public Transaction record(NewTransaction request) {
    return recordOrReplay(request).transaction();
  }

  @Override
  public RecordedTransaction recordOrReplay(NewTransaction request) {
    return request.skipQueue()
        ? RecordedTransaction.created(recordSync(request))
        : recordQueued(request);
  }

  /** 03 §3 step 6 (ticket 13): QUEUED parent plus ENQUEUE outbox event, delivered after commit. */
  private RecordedTransaction recordQueued(NewTransaction request) {
    String tenant = tenant();
    long started = System.nanoTime();
    try {
      requireAvailableMode(request);
      RecordedTransaction recorded = queued.accept(tenant, request);
      if (!recorded.replayed()) {
        LedgerMetrics.counter(
                meters, TOTAL_METRIC, "status", recorded.transaction().status().name())
            .increment();
      }
      return recorded;
    } catch (LedgerException e) {
      LedgerMetrics.counter(meters, REJECTED_METRIC, "reason", e.code().name()).increment();
      throw e;
    } finally {
      LedgerMetrics.timer(meters, DURATION_METRIC, "path", "queued")
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
    }
  }

  private Transaction recordSync(NewTransaction request) {
    String tenant = tenant();
    long started = System.nanoTime();
    try {
      requireAvailableMode(request);
      PreparedTransaction prepared = preparer.prepare(request, TransactionStatus.APPLIED);
      MDC.put(MDC_TRANSACTION_ID, prepared.transactionId());
      PreparedTransaction resolved =
          prepared.between(
              indicators.resolve(prepared.source(), prepared.currency(), prepared.precision()),
              indicators.resolve(
                  prepared.destination(), prepared.currency(), prepared.precision()));
      Transaction applied = applier.apply(tenant, resolved, TransactionApplier.Path.SYNC);
      LedgerMetrics.counter(meters, TOTAL_METRIC, "status", applied.status().name()).increment();
      return applied;
    } catch (LedgerException e) {
      LedgerMetrics.counter(meters, REJECTED_METRIC, "reason", e.code().name()).increment();
      throw e;
    } finally {
      LedgerMetrics.timer(meters, DURATION_METRIC, "path", "direct")
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
      MDC.remove(MDC_TRANSACTION_ID);
    }
  }

  /** Holds arrive with ticket 20; refuse them until then. */
  private static void requireAvailableMode(NewTransaction request) {
    if (request.inflight()) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, "inflight transactions are not available yet");
    }
  }

  private static String tenant() {
    return TenantContext.current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }
}
