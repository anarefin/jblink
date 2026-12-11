package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.ReversalService;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.Refunds;
import com.jblink.ledger.service.domain.Reversals;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Transaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * {@code POST /transactions/{id}/reverse} (jledger 06, D-106). Shares the refund machinery: the
 * target is resolved as a refund unit ({@link RefundTargets}), and the work runs under the same
 * lock {@code refund:{tenant}:{txnId}}, held across the "not yet reversed or refunded" check and
 * the commit, so a transaction is corrected once whichever endpoint is called. The tenant-scoped
 * unique reference {@code <id>_reversal} is the database backstop. The reversal is applied through
 * {@link TransactionApplier} on the sync path (balance locks, version checks).
 */
@Service
public class ReversalServiceImpl implements ReversalService {

  static final String REVERSAL_METRIC = "ledger.reversal.total";

  private final RefundTargets targets;
  private final TransactionPreparer preparer;
  private final TransactionApplier applier;
  private final BalanceLocker locker;
  private final TransactionProperties properties;
  private final MeterRegistry meters;

  public ReversalServiceImpl(
      RefundTargets targets,
      TransactionPreparer preparer,
      TransactionApplier applier,
      BalanceLocker locker,
      TransactionProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    this.targets = targets;
    this.preparer = preparer;
    this.applier = applier;
    this.locker = locker;
    this.properties = properties;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public Transaction reverse(String transactionId) {
    String tenant = TenantContext.require();
    RefundTargets.Targets found = targets.resolve(transactionId);
    if (found.parent()) {
      throw Reversals.parentNotReversible(transactionId);
    }
    String unitId = found.units().getFirst();
    try (BalanceLocker.Held lock = acquire(Refunds.lock(tenant, unitId))) {
      RefundTargets.Unit unit = targets.unit(unitId);
      TransactionEntity original = unit.effective();
      if (Reversals.isReversal(original.getReference(), original.getParentTransaction())) {
        throw Reversals.reversalOfReversal(transactionId);
      }
      if (unit.pending() || !Reversals.reversible(original.getStatus())) {
        throw Reversals.invalidStatus(transactionId, original.getStatus());
      }
      if (targets.refunded(unit)) {
        throw Reversals.alreadyReversed(transactionId);
      }
      PreparedTransaction row =
          RefundServiceImpl.childOf(
              preparer.prepare(
                  Reversals.of(TransactionRows.toModel(original, false)),
                  TransactionStatus.APPLIED),
              original.getTransactionId());
      Transaction written;
      try {
        written = applier.apply(tenant, row, TransactionApplier.Path.SYNC);
      } catch (ConflictException e) {
        if (e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
          throw Reversals.alreadyReversed(transactionId);
        }
        throw e;
      }
      LedgerMetrics.counter(meters, REVERSAL_METRIC).increment();
      return written;
    }
  }

  private BalanceLocker.Held acquire(String key) {
    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(List.of(key), properties.lockWaitTimeout(), properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw locked(e);
    }
    if (held == null) {
      throw locked(null);
    }
    return held;
  }

  private static ResourceLockedException locked(@Nullable InterruptedException cause) {
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, TransactionApplier.LOCK_FAILED_MESSAGE, null, cause);
  }
}
