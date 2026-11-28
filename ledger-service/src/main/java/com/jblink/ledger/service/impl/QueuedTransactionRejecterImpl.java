package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Binds the task's tenant around {@link QueuedRejectionWriter} and counts committed rejections
 * ({@code ledger.transaction.rejected.total{reason}}, {@code ledger.transaction.total{status}}). A
 * copy reference already used means the task is already processed (CG-2).
 */
@Service
public class QueuedTransactionRejecterImpl implements QueuedTransactionRejecter {

  private final QueuedRejectionWriter writer;
  private final MeterRegistry meters;

  public QueuedTransactionRejecterImpl(
      QueuedRejectionWriter writer, ObjectProvider<MeterRegistry> meters) {
    this.writer = writer;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public RejectionOutcome reject(TransactionTask task, String reason, String reasonTag) {
    return TenantContext.callAs(task.tenantId(), () -> rejectBound(task, reason, reasonTag));
  }

  private RejectionOutcome rejectBound(TransactionTask task, String reason, String reasonTag) {
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, task.transactionId());
    try {
      RejectionOutcome outcome = writer.reject(task, reason);
      if (outcome.kind() == RejectionOutcome.Kind.REJECTED) {
        LedgerMetrics.counter(meters, TransactionServiceImpl.REJECTED_METRIC, "reason", reasonTag)
            .increment();
        LedgerMetrics.counter(
                meters,
                TransactionServiceImpl.TOTAL_METRIC,
                "status",
                TransactionStatus.REJECTED.name())
            .increment();
      }
      return outcome;
    } catch (ConflictException e) {
      if (e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
        return RejectionOutcome.alreadyProcessed();
      }
      throw e;
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }
}
