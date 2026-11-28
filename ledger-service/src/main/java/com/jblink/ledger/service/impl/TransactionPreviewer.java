package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.domain.RequestFingerprint;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TransactionPreview;
import org.springframework.stereotype.Component;

/**
 * The dry run of a single {@code POST /transactions} (03 §10; Jblink {@code PreviewTransaction}).
 */
@Component
class TransactionPreviewer {

  static final String QUEUED_NOTE =
      "skip_queue is false: a real call stores the transaction QUEUED and a partition worker"
          + " applies it; the projection shows the worker's outcome against current balances";
  static final String SCHEDULED_NOTE =
      "scheduled_for is ignored in a dry run; the projection shows the effect as if applied now";

  private final TransactionPreparer preparer;
  private final PreviewSupport support;

  TransactionPreviewer(TransactionPreparer preparer, PreviewSupport support) {
    this.preparer = preparer;
    this.support = support;
  }

  TransactionPreview preview(NewTransaction request) {
    TenantContext.require();
    PreviewDraft d = PreviewDraft.of(request);
    if (!request.skipQueue()) {
      d.notes.add(QUEUED_NOTE);
    }
    if (request.scheduledFor() != null) {
      d.notes.add(SCHEDULED_NOTE);
    }
    PreviewBalances set = new PreviewBalances();
    try {
      PreparedTransaction p =
          preparer.prepare(request, PreviewDraft.finalStatus(request.inflight()));
      d.amounts(p.preciseAmount(), p.precision());
      if (support.replayed(
          d,
          request.reference(),
          RequestFingerprint.of(request, p.preciseAmount(), p.precision()))) {
        return support.count("transaction", d.build());
      }
      support.single(set, p, request.skipQueue(), false, null);
      d.balances = set.projections();
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      d.balances = set.unchanged();
    }
    return support.count("transaction", d.build());
  }
}
