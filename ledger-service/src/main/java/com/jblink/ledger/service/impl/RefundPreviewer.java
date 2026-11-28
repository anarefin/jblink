package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.domain.Refunds;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The dry run of {@code POST /refund-transaction/{id}} (03 §8, §10): each unit is checked and
 * reversed by the refund path's own rules ({@link RefundTargets}, {@link Refunds}).
 */
@Component
class RefundPreviewer {

  private final TransactionPreparer preparer;
  private final RefundTargets refundTargets;
  private final PreviewSupport support;

  RefundPreviewer(
      TransactionPreparer preparer, RefundTargets refundTargets, PreviewSupport support) {
    this.preparer = preparer;
    this.refundTargets = refundTargets;
    this.support = support;
  }

  TransactionPreview preview(RefundRequest request) {
    TenantContext.require();
    PreviewDraft d = new PreviewDraft();
    RefundTargets.Targets found = refundTargets.resolve(request.transactionId());
    PreviewBalances set = new PreviewBalances();
    List<String> refunded = new ArrayList<>();
    List<LedgerException> failures = new ArrayList<>();
    BigInteger total = BigInteger.ZERO;
    for (String unitId : found.units()) {
      String shownId = found.parent() ? unitId : request.transactionId();
      try {
        RefundTargets.Unit unit = refundTargets.unit(unitId);
        TransactionEntity reversed = unit.effective();
        boolean pending = unit.pending();
        if (pending
            ? reversed.getStatus() != TransactionStatus.QUEUED || reversed.isInflight()
            : !Refunds.refundable(reversed.getStatus())) {
          throw Refunds.invalidStatus(reversed.getTransactionId(), reversed.getStatus());
        }
        if (refundTargets.refunded(unit)) {
          throw Refunds.alreadyRefunded(shownId);
        }
        boolean sync = request.skipQueue() && !pending;
        NewTransaction refund =
            Refunds.of(
                TransactionRows.toModel(reversed, false),
                request.description(),
                request.metaData(),
                sync);
        PreparedTransaction row =
            preparer.prepare(refund, PreviewDraft.finalStatus(refund.inflight()));
        if (support.reader.referenceExists(row.reference())) {
          throw Refunds.alreadyRefunded(shownId);
        }
        boolean subtract = support.subtractsQueued(row, sync);
        String source =
            support.reader.read(
                set, row.source(), row.currency(), PreviewBalances.SOURCE, subtract);
        String destination =
            support.reader.read(
                set, row.destination(), row.currency(), PreviewBalances.DESTINATION, subtract);
        set.transfer(
            source,
            destination,
            row.preciseAmount(),
            row.inflight(),
            row.currency(),
            row.precision(),
            row.allowOverdraft(),
            row.overdraftLimit(),
            subtract,
            sync);
        if (pending) {
          d.notes.add(
              "transaction %s is still queued: its refund is queued behind it and applies once it"
                      .formatted(reversed.getTransactionId())
                  + " is applied");
        }
        total = total.add(row.preciseAmount());
        d.currency = row.currency();
        d.precision = row.precision();
        d.reference = row.reference();
        d.status = row.status();
        if (found.parent()) {
          d.legs.add(
              new LegProjection(
                  reversed.getTransactionId(),
                  PreviewBalances.SOURCE,
                  row.reference(),
                  row.preciseAmount(),
                  row.amount()));
        }
        refunded.add(row.reference());
      } catch (NotFoundException e) {
        if (!found.parent()) {
          throw e;
        }
        failures.add(e);
      } catch (LedgerException e) {
        failures.add(e);
      }
    }
    d.amounts(total, d.precision);
    try {
      if (found.parent()) {
        Refunds.settle(request.transactionId(), refunded, failures);
      } else if (!failures.isEmpty()) {
        throw failures.getFirst();
      }
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
    }
    if (!request.skipQueue()) {
      d.notes.add(TransactionPreviewer.QUEUED_NOTE);
    }
    d.notes.add(
        found.parent()
            ? "projected refund of %d leg(s) under %s"
                .formatted(found.units().size(), request.transactionId())
            : "projected refund of transaction %s".formatted(request.transactionId()));
    d.balances = refunded.isEmpty() ? set.unchanged() : set.projections();
    return support.count("refund", d.build());
  }
}
