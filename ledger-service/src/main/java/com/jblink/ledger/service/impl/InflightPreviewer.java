package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.InflightActionQueue;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.domain.InflightSettlement;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The dry run of {@code PUT /transactions/inflight/{id}} (03 §7, §10), on the real path's own code:
 * the legs ({@link InflightLegs}), the leg iteration of the sync call ({@link
 * InflightServiceImpl#settleEachNow}), the replay, pre-validation and pending-action rules of the
 * queued call, and each leg's amount ({@link InflightSettlement#settleAmount}).
 */
@Component
class InflightPreviewer {

  static final String VOID_AMOUNT_NOTE =
      "amount is ignored when voiding; a void always releases the full remaining hold";
  static final String QUEUED_ACTION_NOTE =
      "skip_queue is false: a real call queues the action (the hold is answered with queued:"
          + " true) and a worker settles it; the projection shows the worker's outcome";

  private final InflightLegs inflightLegs;
  private final ObjectProvider<InflightActionQueue> actionQueue;
  private final PreviewSupport support;

  InflightPreviewer(
      InflightLegs inflightLegs,
      ObjectProvider<InflightActionQueue> actionQueue,
      PreviewSupport support) {
    this.inflightLegs = inflightLegs;
    this.actionQueue = actionQueue;
    this.support = support;
  }

  TransactionPreview preview(InflightActionRequest request) {
    return support.count("inflight", project(TenantContext.require(), request));
  }

  /** The preview of one action, uncounted (a bulk inflight item counts with its batch). */
  TransactionPreview project(String tenant, InflightActionRequest request) {
    InflightAction action = request.action();
    PreviewDraft d = new PreviewDraft();
    d.operation = action.wire();
    d.status = InflightActionWriter.childStatus(action);
    if (action == InflightAction.VOID
        && (request.amount() != null || request.preciseAmount() != null)) {
      d.notes.add(VOID_AMOUNT_NOTE);
    }
    List<InflightLegs.Leg> found;
    try {
      found = inflightLegs.of(request.transactionId());
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      return d.build();
    }
    InflightLegs.Leg first = found.getFirst();
    d.currency = first.row().currency();
    d.precision = first.row().precision();
    PreviewBalances set = new PreviewBalances();
    try {
      if (request.skipQueue()) {
        InflightServiceImpl.settleEachNow(
            request,
            found,
            (leg, requested, childReference) -> {
              settleLeg(d, set, leg, action, requested, childReference, found.size());
              return Boolean.TRUE;
            });
      } else {
        d.notes.add(QUEUED_ACTION_NOTE);
        settleQueued(d, set, tenant, request, found);
      }
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
    }
    d.balances = d.wouldApply ? set.projections() : set.unchanged();
    return d.build();
  }

  /**
   * IF-7 ({@code InflightServiceImpl.enqueue}): a replay of the reference, the pre-validation, the
   * one-pending-action rule (a read of the pending marker, never a {@code SET}), then the worker's
   * settlement of every leg, skipping legs already final.
   */
  private void settleQueued(
      PreviewDraft d,
      PreviewBalances set,
      String tenant,
      InflightActionRequest request,
      List<InflightLegs.Leg> found) {
    String reference = request.reference();
    if (reference != null) {
      Optional<Transaction> replayed =
          InflightServiceImpl.replayAll(inflightLegs, request, reference, found);
      if (replayed.isPresent()) {
        d.replayedAs(replayed.get().transactionId());
        return;
      }
    }
    InflightServiceImpl.preValidate(
        request.action(),
        InflightLegs.requested(
            found.getFirst().row(), request.action(), request.amount(), request.preciseAmount()),
        found);
    InflightActionQueue queue = actionQueue.getIfAvailable();
    if (queue != null && queue.pending(tenant, request.transactionId())) {
      throw new ConflictException(ErrorCode.GEN_CONFLICT, InflightServiceImpl.ALREADY_QUEUED);
    }
    boolean settled = false;
    for (InflightLegs.Leg leg : found) {
      String childReference =
          InflightKeys.childReference(
              leg.row().transactionId(), request.action(), reference, null, found.size());
      try {
        settleLeg(
            d,
            set,
            leg,
            request.action(),
            InflightLegs.requested(
                leg.row(), request.action(), request.amount(), request.preciseAmount()),
            childReference,
            found.size());
        settled = true;
      } catch (LedgerException e) {
        if (!InflightServiceImpl.terminal(e)) {
          throw e;
        }
      }
    }
    if (!settled) {
      d.wouldApply = false;
      d.notes.add("every leg is already final; the worker settles nothing");
    }
  }

  /**
   * One leg as {@link InflightActionWriter#settle} settles it: an earlier child under the reference
   * (replayed, nothing moves), then {@link InflightSettlement#settleAmount} from what remains, then
   * the inflight sums of both balances (IF-3, IF-4).
   */
  private void settleLeg(
      PreviewDraft d,
      PreviewBalances set,
      InflightLegs.Leg leg,
      InflightAction action,
      @Nullable BigInteger requested,
      @Nullable String childReference,
      int legs) {
    PreparedTransaction row = leg.row();
    if (childReference != null) {
      Optional<Transaction> earlier =
          inflightLegs.replay(childReference, row.transactionId(), action, requested);
      if (earlier.isPresent()) {
        d.notes.add(
            "leg %s was already settled by %s under reference %s; a real call replays it"
                .formatted(row.transactionId(), earlier.get().transactionId(), childReference));
        return;
      }
    }
    BigInteger x =
        InflightSettlement.settleAmount(
            action == InflightAction.COMMIT,
            leg.voided(),
            row.preciseAmount(),
            leg.remaining(),
            requested,
            row.currency(),
            row.precision());
    String source =
        support.reader.read(set, row.source(), row.currency(), PreviewBalances.SOURCE, false);
    String destination =
        support.reader.read(
            set, row.destination(), row.currency(), PreviewBalances.DESTINATION, false);
    if (action == InflightAction.COMMIT) {
      set.commit(source, destination, x);
    } else {
      set.release(source, destination, x);
    }
    d.preciseAmount = d.preciseAmount.add(x);
    if (legs > 1) {
      d.legs.add(
          new LegProjection(
              row.transactionId(),
              PreviewBalances.SOURCE,
              childReference,
              x,
              Money.amount(x, row.precision())));
    }
  }
}
