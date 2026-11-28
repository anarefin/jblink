package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.domain.SplitFingerprint;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The dry run of a split {@code POST /transactions} (03 §5, §10), also used for the split items of
 * a bulk preview. The legs are the real path's own rows ({@link SplitLegs#rows}): the same
 * allocation, references {@code <ref>_<n>}, sides and amounts the split service records.
 */
@Component
class SplitPreviewer {

  static final String INDEPENDENT_LEGS_NOTE =
      "skip_queue is false: each leg is queued and applied on its own, so each is projected"
          + " against current balances rather than cumulatively";

  private final TransactionPreparer preparer;
  private final SplitLegs splitLegs;
  private final PreviewSupport support;

  SplitPreviewer(TransactionPreparer preparer, SplitLegs splitLegs, PreviewSupport support) {
    this.preparer = preparer;
    this.splitLegs = splitLegs;
    this.support = support;
  }

  TransactionPreview preview(NewSplitTransaction request) {
    TenantContext.require();
    NewTransaction base = request.transaction();
    boolean sync = base.skipQueue();
    PreviewDraft d = PreviewDraft.of(base);
    if (base.scheduledFor() != null) {
      d.notes.add(TransactionPreviewer.SCHEDULED_NOTE);
    }
    if (!sync) {
      d.notes.add(INDEPENDENT_LEGS_NOTE);
    }
    PreviewBalances shared = new PreviewBalances();
    try {
      PreparedTransaction p = preparer.prepare(base, PreviewDraft.finalStatus(base.inflight()));
      d.amounts(p.preciseAmount(), p.precision());
      if (support.replayed(
          d, base.reference(), SplitFingerprint.of(request, p.preciseAmount(), p.precision()))) {
        return support.count("split", d.build());
      }
      project(d, shared, p, request);
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      d.balances = shared.unchanged();
    }
    return support.count("split", d.build());
  }

  /** The legs of {@code request} (prepared as {@code p}) on the path {@code p} takes. */
  void project(
      PreviewDraft d, PreviewBalances set, PreparedTransaction p, NewSplitTransaction request) {
    List<PreparedTransaction> legs = splitLegs.rows(p, request);
    boolean onSources = SplitLegs.onSources(request);
    if (p.skipQueue()) {
      projectSync(d, set, p, legs, onSources);
    } else {
      projectQueued(d, p, legs, onSources);
    }
  }

  /**
   * The sync split (Jblink {@code processTxns}): legs in order against one working set, a zero leg
   * dropped, stopping at the first failing leg. The legs before it really stay applied unless the
   * split is atomic, which then refunds or voids them.
   */
  private void projectSync(
      PreviewDraft d,
      PreviewBalances set,
      PreparedTransaction p,
      List<PreparedTransaction> legs,
      boolean onSources) {
    boolean subtract = support.subtractsQueued(p, true);
    int applied = 0;
    for (int i = 0; i < legs.size(); i++) {
      PreparedTransaction leg = legs.get(i);
      if (leg.preciseAmount().signum() == 0) {
        d.notes.add(
            "leg %d (%s) is zero and is dropped".formatted(i + 1, identifier(leg, onSources)));
        continue;
      }
      try {
        String[] pair = read(set, leg, subtract);
        if (support.reader.referenceExists(leg.reference())) {
          throw PreviewSupport.duplicateReference(leg.reference());
        }
        transfer(set, leg, pair, subtract);
      } catch (LedgerException e) {
        if (applied > 0) {
          d.notes.add(
              p.atomic()
                  ? "a real call stops at leg %d; the %d leg(s) before it are applied and then"
                          .formatted(i + 1, applied)
                      + " refunded or voided (atomic)"
                  : "a real call stops at leg %d; the %d leg(s) before it stay applied"
                      .formatted(i + 1, applied));
        }
        d.reject(e);
        break;
      }
      applied++;
      d.legs.add(projection(leg, onSources));
    }
    d.balances = set.projections();
  }

  /**
   * The queued split (03 §3 step 7): every leg is stored QUEUED together (both balances, currency,
   * precision and reference of each, all or nothing), then each leg is applied by the worker on its
   * own, a zero leg refused.
   */
  private void projectQueued(
      PreviewDraft d, PreparedTransaction p, List<PreparedTransaction> legs, boolean onSources) {
    boolean subtract = support.subtractsQueued(p, false);
    PreviewBalances accepted = new PreviewBalances();
    try {
      List<String[]> pairs = new ArrayList<>();
      for (PreparedTransaction leg : legs) {
        pairs.add(read(accepted, leg, subtract));
      }
      for (int i = 0; i < legs.size(); i++) {
        accepted.check(pairs.get(i)[0], p.currency(), p.precision());
        accepted.check(pairs.get(i)[1], p.currency(), p.precision());
        if (support.reader.referenceExists(legs.get(i).reference())) {
          throw PreviewSupport.duplicateReference(legs.get(i).reference());
        }
      }
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      d.balances = accepted.unchanged();
      return;
    }
    for (PreparedTransaction leg : legs) {
      PreviewBalances own = new PreviewBalances();
      try {
        if (leg.preciseAmount().signum() == 0) {
          throw new ValidationException(
              ErrorCode.TXN_VALIDATION_ERROR, QueuedTransactionProcessorImpl.ZERO_AMOUNT);
        }
        transfer(own, leg, read(own, leg, subtract), subtract);
        d.legs.add(projection(leg, onSources));
        d.balances.addAll(own.projections());
      } catch (LedgerException e) {
        d.reject(e);
        d.balances.addAll(own.unchanged());
      }
    }
  }

  /** Both sides of {@code leg} read into {@code set}; never one balance twice. */
  private String[] read(PreviewBalances set, PreparedTransaction leg, boolean subtract) {
    String source =
        support.reader.read(set, leg.source(), leg.currency(), PreviewBalances.SOURCE, subtract);
    String destination =
        support.reader.read(
            set, leg.destination(), leg.currency(), PreviewBalances.DESTINATION, subtract);
    if (source.equals(destination)) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, SplitTransactionServiceImpl.SAME_BALANCE);
    }
    return new String[] {source, destination};
  }

  private static void transfer(
      PreviewBalances set, PreparedTransaction leg, String[] pair, boolean subtract) {
    set.transfer(
        pair[0],
        pair[1],
        leg.preciseAmount(),
        leg.inflight(),
        leg.currency(),
        leg.precision(),
        leg.allowOverdraft(),
        leg.overdraftLimit(),
        subtract,
        true);
  }

  private static String identifier(PreparedTransaction leg, boolean onSources) {
    return onSources ? leg.source() : leg.destination();
  }

  private static LegProjection projection(PreparedTransaction leg, boolean onSources) {
    return new LegProjection(
        identifier(leg, onSources),
        onSources ? PreviewBalances.SOURCE : PreviewBalances.DESTINATION,
        leg.reference(),
        leg.preciseAmount(),
        leg.amount());
  }
}
