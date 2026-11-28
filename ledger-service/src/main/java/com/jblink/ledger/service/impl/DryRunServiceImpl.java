package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.DryRunService;
import com.jblink.ledger.service.InflightActionQueue;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.domain.InflightSettlement;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.domain.QueuedDebitRule;
import com.jblink.ledger.service.domain.Refunds;
import com.jblink.ledger.service.domain.RequestFingerprint;
import com.jblink.ledger.service.domain.SplitAllocation;
import com.jblink.ledger.service.domain.SplitAllocation.Leg;
import com.jblink.ledger.service.domain.SplitAllocation.Share;
import com.jblink.ledger.service.domain.SplitFingerprint;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import com.jblink.ledger.service.model.TransactionPreview.Rejection;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * The dry-run engine (03 §10; Blnk {@code transaction_dryrun.go}, {@code _bulk.go}, {@code
 * _inflight.go}). Each preview replays the real path's checks, in the real path's order, against a
 * {@link PreviewBalances} working set read through {@link PreviewReader}, and reuses the real
 * path's own rules ({@link TransactionPreparer}, {@link SplitAllocation}, {@link Refunds}, {@link
 * InflightLegs}, {@link InflightSettlement}, {@link com.jblink.ledger.service.domain.FundsCheck})
 * so the projection cannot drift from enforcement. Not {@code @Transactional}: every read runs in
 * its own read-only transaction, and nothing is ever written, locked or enqueued. The funds check
 * subtracts queued debits by the rule of the path the request would take (D-14): always on the sync
 * path, and on the worker path only under {@code enable-queued-checks}.
 */
@Service
public class DryRunServiceImpl implements DryRunService {

  static final String METRIC = "ledger.transaction.dry_run.total";

  static final String QUEUED_NOTE =
      "skip_queue is false: a real call stores the transaction QUEUED and a partition worker"
          + " applies it; the projection shows the worker's outcome against current balances";
  static final String SCHEDULED_NOTE =
      "scheduled_for is ignored in a dry run; the projection shows the effect as if applied now";
  static final String INDEPENDENT_LEGS_NOTE =
      "skip_queue is false: each leg is queued and applied on its own, so each is projected"
          + " against current balances rather than cumulatively";
  static final String VOID_AMOUNT_NOTE =
      "amount is ignored when voiding; a void always releases the full remaining hold";
  static final String QUEUED_ACTION_NOTE =
      "skip_queue is false: a real call queues the action (the hold is answered with queued:"
          + " true) and a worker settles it; the projection shows the worker's outcome";
  static final String BULK_INDEPENDENT_NOTE =
      "items are queued and applied by the partition workers, so each item is projected"
          + " independently against current balances";
  static final String BULK_ATOMIC_NOTE =
      "an atomic batch compensates on failure by refunding applied items and voiding inflight"
          + " ones rather than rolling them back";
  static final String BULK_ASYNC_NOTE =
      "run_async is ignored in a dry run; the projection is returned immediately";
  static final String BULK_INFLIGHT_NOTE =
      "items are settled concurrently, so each is projected independently against current"
          + " balances";

  private final TransactionPreparer preparer;
  private final PreviewReader reader;
  private final boolean replayOff;
  private final RefundTargets refundTargets;
  private final InflightLegs inflightLegs;
  private final ObjectProvider<InflightActionQueue> actionQueue;
  private final MeterRegistry meters;

  public DryRunServiceImpl(
      TransactionPreparer preparer,
      PreviewReader reader,
      RefundTargets refundTargets,
      InflightLegs inflightLegs,
      ObjectProvider<InflightActionQueue> actionQueue,
      TransactionProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    this.preparer = preparer;
    this.reader = reader;
    this.replayOff = !properties.idempotentReplay();
    this.refundTargets = refundTargets;
    this.inflightLegs = inflightLegs;
    this.actionQueue = actionQueue;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  // ---------------------------------------------------------------- POST /transactions (single)

  @Override
  public TransactionPreview transaction(NewTransaction request) {
    tenant();
    Draft d = Draft.of(request);
    if (!request.skipQueue()) {
      d.notes.add(QUEUED_NOTE);
    }
    if (request.scheduledFor() != null) {
      d.notes.add(SCHEDULED_NOTE);
    }
    PreviewBalances set = new PreviewBalances();
    try {
      PreparedTransaction p = preparer.prepare(request, finalStatus(request.inflight()));
      d.amounts(p.preciseAmount(), p.precision());
      if (replayed(
          d,
          request.reference(),
          RequestFingerprint.of(request, p.preciseAmount(), p.precision()))) {
        return count("transaction", d.build());
      }
      single(set, p, request.skipQueue(), false, null);
      d.balances = set.projections();
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      d.balances = set.unchanged();
    }
    return count("transaction", d.build());
  }

  /**
   * One transfer as {@code POST /transactions} or a bulk item runs it. Sync (03 §4): the reference
   * (replay off, or no replay as in bulk), then both balances, currency, precision, funds, and a
   * write whose sides are one row conflicts. Queued (03 §3 step 6, then the worker): both balances,
   * currency and precision at acceptance, the reference at the insert, then the worker's funds
   * check.
   *
   * @param seen references used earlier in the same batch, or {@code null}
   */
  private String[] single(
      PreviewBalances set,
      PreparedTransaction p,
      boolean sync,
      boolean bulkItem,
      @Nullable Set<String> seen) {
    boolean checkReference = bulkItem || replayOff;
    boolean subtract = subtractsQueued(p, sync);
    if (sync && checkReference) {
      checkReference(p.reference(), seen);
    }
    String source = reader.read(set, p.source(), p.currency(), PreviewBalances.SOURCE, subtract);
    String destination =
        reader.read(set, p.destination(), p.currency(), PreviewBalances.DESTINATION, subtract);
    if ((bulkItem || !sync) && source.equals(destination)) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, SplitTransactionServiceImpl.SAME_BALANCE);
    }
    if (!sync) {
      set.check(source, p.currency(), p.precision());
      set.check(destination, p.currency(), p.precision());
      if (checkReference) {
        checkReference(p.reference(), seen);
      }
    }
    set.transfer(
        source,
        destination,
        p.preciseAmount(),
        p.inflight(),
        p.currency(),
        p.precision(),
        p.allowOverdraft(),
        p.overdraftLimit(),
        subtract,
        true);
    return new String[] {source, destination};
  }

  // ---------------------------------------------------------------- POST /transactions (split)

  @Override
  public TransactionPreview split(NewSplitTransaction request) {
    tenant();
    NewTransaction base = request.transaction();
    boolean sync = base.skipQueue();
    Draft d = Draft.of(base);
    if (base.scheduledFor() != null) {
      d.notes.add(SCHEDULED_NOTE);
    }
    if (!sync) {
      d.notes.add(INDEPENDENT_LEGS_NOTE);
    }
    PreviewBalances shared = new PreviewBalances();
    try {
      PreparedTransaction p = preparer.prepare(base, finalStatus(base.inflight()));
      d.amounts(p.preciseAmount(), p.precision());
      if (replayed(
          d, base.reference(), SplitFingerprint.of(request, p.preciseAmount(), p.precision()))) {
        return count("split", d.build());
      }
      boolean onSources = !request.sources().isEmpty();
      List<Distribution> side = onSources ? request.sources() : request.destinations();
      List<Leg> legs =
          SplitAllocation.legs(
              p.preciseAmount(),
              side.stream()
                  .map(s -> new Share(s.identifier(), s.distribution(), s.preciseDistribution()))
                  .toList(),
              p.precision());
      if (sync) {
        splitSync(d, shared, p, legs, onSources);
      } else {
        splitQueued(d, p, legs, onSources);
      }
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      d.balances = shared.unchanged();
    }
    return count("split", d.build());
  }

  /**
   * The sync split (Blnk {@code processTxns}): legs in order against one working set, a zero leg
   * dropped, stopping at the first failing leg. The legs before it really stay applied unless the
   * split is atomic, which then refunds or voids them.
   */
  private void splitSync(
      Draft d, PreviewBalances set, PreparedTransaction p, List<Leg> legs, boolean onSources) {
    boolean subtract = subtractsQueued(p, true);
    int applied = 0;
    for (int i = 0; i < legs.size(); i++) {
      Leg leg = legs.get(i);
      String reference = p.reference() + "_" + (i + 1);
      if (leg.amount().signum() == 0) {
        d.notes.add("leg %d (%s) is zero and is dropped".formatted(i + 1, leg.identifier()));
        continue;
      }
      try {
        String source =
            reader.read(
                set,
                onSources ? leg.identifier() : p.source(),
                p.currency(),
                PreviewBalances.SOURCE,
                subtract);
        String destination =
            reader.read(
                set,
                onSources ? p.destination() : leg.identifier(),
                p.currency(),
                PreviewBalances.DESTINATION,
                subtract);
        if (source.equals(destination)) {
          throw new ValidationException(
              ErrorCode.TXN_VALIDATION_ERROR, SplitTransactionServiceImpl.SAME_BALANCE);
        }
        if (reader.referenceExists(reference)) {
          throw duplicateReference(reference);
        }
        set.transfer(
            source,
            destination,
            leg.amount(),
            p.inflight(),
            p.currency(),
            p.precision(),
            p.allowOverdraft(),
            p.overdraftLimit(),
            subtract,
            true);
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
      d.legs.add(legProjection(leg, onSources, reference, p.precision()));
    }
    d.balances = set.projections();
  }

  /**
   * The queued split (03 §3 step 7): every leg is stored QUEUED together (both balances, currency,
   * precision and reference of each, all or nothing), then each leg is applied by the worker on its
   * own, a zero leg refused.
   */
  private void splitQueued(Draft d, PreparedTransaction p, List<Leg> legs, boolean onSources) {
    boolean subtract = subtractsQueued(p, false);
    PreviewBalances accepted = new PreviewBalances();
    List<String[]> pairs = new ArrayList<>();
    try {
      for (Leg leg : legs) {
        String source =
            reader.read(
                accepted,
                onSources ? leg.identifier() : p.source(),
                p.currency(),
                PreviewBalances.SOURCE,
                subtract);
        String destination =
            reader.read(
                accepted,
                onSources ? p.destination() : leg.identifier(),
                p.currency(),
                PreviewBalances.DESTINATION,
                subtract);
        if (source.equals(destination)) {
          throw new ValidationException(
              ErrorCode.TXN_VALIDATION_ERROR, SplitTransactionServiceImpl.SAME_BALANCE);
        }
        pairs.add(new String[] {source, destination});
      }
      for (int i = 0; i < legs.size(); i++) {
        accepted.check(pairs.get(i)[0], p.currency(), p.precision());
        accepted.check(pairs.get(i)[1], p.currency(), p.precision());
        String reference = p.reference() + "_" + (i + 1);
        if (reader.referenceExists(reference)) {
          throw duplicateReference(reference);
        }
      }
    } catch (NotFoundException e) {
      throw e;
    } catch (LedgerException e) {
      d.reject(e);
      d.balances = accepted.unchanged();
      return;
    }
    for (int i = 0; i < legs.size(); i++) {
      Leg leg = legs.get(i);
      PreviewBalances own = new PreviewBalances();
      try {
        if (leg.amount().signum() == 0) {
          throw new ValidationException(
              ErrorCode.TXN_VALIDATION_ERROR, QueuedTransactionProcessorImpl.ZERO_AMOUNT);
        }
        String source =
            reader.read(
                own,
                onSources ? leg.identifier() : p.source(),
                p.currency(),
                PreviewBalances.SOURCE,
                subtract);
        String destination =
            reader.read(
                own,
                onSources ? p.destination() : leg.identifier(),
                p.currency(),
                PreviewBalances.DESTINATION,
                subtract);
        own.transfer(
            source,
            destination,
            leg.amount(),
            p.inflight(),
            p.currency(),
            p.precision(),
            p.allowOverdraft(),
            p.overdraftLimit(),
            subtract,
            true);
        d.legs.add(legProjection(leg, onSources, p.reference() + "_" + (i + 1), p.precision()));
        d.balances.addAll(own.projections());
      } catch (LedgerException e) {
        d.reject(e);
        d.balances.addAll(own.unchanged());
      }
    }
  }

  private static LegProjection legProjection(
      Leg leg, boolean onSources, String reference, long precision) {
    return new LegProjection(
        leg.identifier(),
        onSources ? PreviewBalances.SOURCE : PreviewBalances.DESTINATION,
        reference,
        leg.amount(),
        Money.amount(leg.amount(), precision));
  }

  // ---------------------------------------------------------------- POST /refund-transaction/{id}

  @Override
  public TransactionPreview refund(RefundRequest request) {
    tenant();
    Draft d = new Draft();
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
        PreparedTransaction row = preparer.prepare(refund, finalStatus(refund.inflight()));
        if (reader.referenceExists(row.reference())) {
          throw Refunds.alreadyRefunded(shownId);
        }
        boolean subtract = subtractsQueued(row, sync);
        String source =
            reader.read(set, row.source(), row.currency(), PreviewBalances.SOURCE, subtract);
        String destination =
            reader.read(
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
      d.notes.add(QUEUED_NOTE);
    }
    d.notes.add(
        found.parent()
            ? "projected refund of %d leg(s) under %s"
                .formatted(found.units().size(), request.transactionId())
            : "projected refund of transaction %s".formatted(request.transactionId()));
    d.balances = refunded.isEmpty() ? set.unchanged() : set.projections();
    return count("refund", d.build());
  }

  // ---------------------------------------------------------------- PUT
  // /transactions/inflight/{id}

  @Override
  public TransactionPreview inflight(InflightActionRequest request) {
    String tenant = tenant();
    TransactionPreview preview = inflightPreview(tenant, request);
    return count("inflight", preview);
  }

  private TransactionPreview inflightPreview(String tenant, InflightActionRequest request) {
    InflightAction action = request.action();
    Draft d = new Draft();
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
        settleNow(d, set, request, found);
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

  /** IF-9 ({@code InflightServiceImpl.actNow}): one hold's error is the answer; legs settle on. */
  private void settleNow(
      Draft d, PreviewBalances set, InflightActionRequest request, List<InflightLegs.Leg> found) {
    boolean settled = false;
    LedgerException firstError = null;
    for (InflightLegs.Leg leg : found) {
      String childReference =
          InflightKeys.childReference(
              leg.row().transactionId(), request.action(), request.reference(), null, found.size());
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
        if (found.size() == 1 || !InflightServiceImpl.terminal(e)) {
          throw e;
        }
        if (firstError == null) {
          firstError = e;
        }
      }
    }
    if (!settled) {
      throw firstError == null
          ? new ValidationException(ErrorCode.TXN_NOT_INFLIGHT, InflightSettlement.NOT_INFLIGHT)
          : firstError;
    }
  }

  /**
   * IF-7 ({@code InflightServiceImpl.enqueue}): a replay of the reference, the pre-validation, the
   * one-pending-action rule (a read of the pending marker, never a {@code SET}), then the worker's
   * settlement of every leg, skipping legs already final.
   */
  private void settleQueued(
      Draft d,
      PreviewBalances set,
      String tenant,
      InflightActionRequest request,
      List<InflightLegs.Leg> found) {
    InflightLegs.Leg representative = found.getFirst();
    BigInteger requested =
        InflightLegs.requested(
            representative.row(), request.action(), request.amount(), request.preciseAmount());
    String reference = request.reference();
    if (reference != null) {
      Optional<Transaction> replayed = replayAll(request.action(), reference, requested, found);
      if (replayed.isPresent()) {
        d.replayedAs(replayed.get().transactionId());
        return;
      }
    }
    InflightServiceImpl.preValidate(request.action(), requested, found);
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
        settleLeg(d, set, leg, request.action(), requested, childReference, found.size());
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

  private Optional<Transaction> replayAll(
      InflightAction action,
      String reference,
      @Nullable BigInteger requested,
      List<InflightLegs.Leg> found) {
    Transaction first = null;
    for (InflightLegs.Leg leg : found) {
      String childReference =
          InflightKeys.childReference(
              leg.row().transactionId(), action, reference, null, found.size());
      Optional<Transaction> child =
          inflightLegs.replay(
              Objects.requireNonNull(childReference), leg.row().transactionId(), action, requested);
      if (child.isEmpty()) {
        return Optional.empty();
      }
      if (first == null) {
        first = child.get();
      }
    }
    return Optional.ofNullable(first);
  }

  /**
   * One leg as {@link InflightActionWriter#settle} settles it: an earlier child under the reference
   * (replayed, nothing moves), the leg not voided, the commit or void amount from what remains,
   * then the inflight sums of both balances (IF-3, IF-4).
   */
  private void settleLeg(
      Draft d,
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
    if (leg.voided()) {
      throw new ConflictException(ErrorCode.TXN_ALREADY_VOIDED, InflightSettlement.ALREADY_VOIDED);
    }
    BigInteger x =
        action == InflightAction.COMMIT
            ? InflightSettlement.commitAmount(
                row.preciseAmount(), leg.remaining(), requested, row.currency(), row.precision())
            : InflightSettlement.voidAmount(leg.remaining());
    String source = reader.read(set, row.source(), row.currency(), PreviewBalances.SOURCE, false);
    String destination =
        reader.read(set, row.destination(), row.currency(), PreviewBalances.DESTINATION, false);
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

  // ---------------------------------------------------------------- POST /transactions/bulk

  @Override
  public BulkPreview bulk(NewBulkTransaction request) {
    tenant();
    List<NewTransaction> items = request.transactions();
    boolean cumulative = items.stream().allMatch(t -> t.skipQueue() || request.skipQueue());
    List<String> notes = new ArrayList<>();
    if (!cumulative) {
      notes.add(BULK_INDEPENDENT_NOTE);
    }
    if (request.atomic()) {
      notes.add(BULK_ATOMIC_NOTE);
    }
    if (request.runAsync()) {
      notes.add(BULK_ASYNC_NOTE);
    }
    PreviewBalances shared = new PreviewBalances();
    Set<String> seen = new HashSet<>();
    List<TransactionPreview> results = new ArrayList<>(items.size());
    boolean wouldApply = true;
    Integer stoppedAt = null;
    for (int i = 0; i < items.size(); i++) {
      NewTransaction item = BulkTransactionServiceImpl.item(items.get(i), i, request);
      Draft d = Draft.of(item);
      if (stoppedAt != null) {
        d.wouldApply = false;
        d.notes.add("not attempted: a real batch stops at transactions[%d]".formatted(stoppedAt));
        results.add(d.build());
        continue;
      }
      PreviewBalances set = cumulative ? shared : new PreviewBalances();
      NewSplitTransaction split = request.split(i);
      try {
        PreparedTransaction p = preparer.prepare(item, finalStatus(item.inflight()));
        d.amounts(p.preciseAmount(), p.precision());
        Map<String, BalanceAmounts> before = cumulative ? set.amountsById() : Map.of();
        if (split != null) {
          // A split item is recorded one item per leg (03 §11 as built), as the split path does.
          NewSplitTransaction splitItem =
              new NewSplitTransaction(item, split.sources(), split.destinations());
          List<Leg> legs = SplitLegs.allocate(p, splitItem);
          boolean onSources = SplitLegs.onSources(splitItem);
          if (item.skipQueue()) {
            splitSync(d, set, p, legs, onSources);
          } else {
            splitQueued(d, p, legs, onSources);
          }
          if (cumulative) {
            Map<String, BalanceAmounts> after = set.amountsById();
            String[] touched =
                after.entrySet().stream()
                    .filter(e -> !e.getValue().equals(before.get(e.getKey())))
                    .map(Map.Entry::getKey)
                    .toArray(String[]::new);
            d.balances = step(set, before, touched);
            if (!d.wouldApply) {
              stoppedAt = i;
            }
          }
        } else {
          String[] pair = single(set, p, item.skipQueue(), true, seen);
          d.balances = cumulative ? step(set, before, pair) : set.projections();
        }
      } catch (LedgerException e) {
        d.reject(e);
        d.balances = cumulative ? List.of() : set.unchanged();
        if (cumulative) {
          stoppedAt = i;
        }
      }
      seen.add(item.reference());
      wouldApply &= d.wouldApply;
      results.add(d.build());
    }
    if (stoppedAt != null && request.atomic()) {
      notes.add(
          "transactions[%d] fails, so the %d item(s) before it are refunded or voided (atomic)"
              .formatted(stoppedAt, stoppedAt));
    } else if (stoppedAt != null) {
      notes.add(
          "transactions[%d] fails, so a real batch stops there; the %d item(s) before it stay"
                  .formatted(stoppedAt, stoppedAt)
              + " applied");
    }
    BulkPreview preview =
        new BulkPreview(
            wouldApply,
            cumulative,
            request.atomic(),
            results,
            cumulative ? shared.projections() : List.of(),
            notes);
    LedgerMetrics.counter(meters, METRIC, "endpoint", "bulk", "would_apply", flag(wouldApply))
        .increment();
    return preview;
  }

  /** One cumulative item's balances, from the batch's state before it to after it. */
  private static List<BalanceProjection> step(
      PreviewBalances set, Map<String, BalanceAmounts> before, String[] pair) {
    List<BalanceProjection> out = new ArrayList<>(2);
    for (String id : new LinkedHashSet<>(List.of(pair))) {
      BalanceProjection now = set.projection(id);
      BalanceAmounts was = before.get(id);
      out.add(
          new BalanceProjection(
              now.balanceId(),
              now.role(),
              now.currency(),
              now.virtual(),
              was == null ? now.current() : was,
              now.resulting(),
              now.queuedDebit()));
    }
    return out;
  }

  // ---------------------------------------------------------------- bulk inflight

  @Override
  public BulkPreview bulkInflight(
      InflightAction action, List<BulkInflightItem> items, boolean skipQueue) {
    String tenant = tenant();
    List<String> notes = new ArrayList<>(List.of(BULK_INFLIGHT_NOTE));
    Set<String> ids = new HashSet<>();
    Set<String> repeated = new LinkedHashSet<>();
    for (BulkInflightItem item : items) {
      if (!ids.add(item.transactionId())) {
        repeated.add(item.transactionId());
      }
    }
    if (!repeated.isEmpty()) {
      notes.add(
          ("transaction id appears more than once in this batch (%s); the occurrences settle the"
                  + " same hold, so only one of them can succeed and which one is not determined")
              .formatted(String.join(", ", repeated)));
    }
    List<TransactionPreview> results = new ArrayList<>(items.size());
    boolean wouldApply = true;
    for (BulkInflightItem item : items) {
      InflightActionRequest one =
          new InflightActionRequest(
              item.transactionId(), action, item.amount(), item.preciseAmount(), null, skipQueue);
      TransactionPreview result;
      try {
        result = inflightPreview(tenant, one);
      } catch (LedgerException e) {
        Draft d = new Draft();
        d.operation = action.wire();
        d.reject(e);
        result = d.build();
      }
      wouldApply &= result.wouldApply();
      results.add(result);
    }
    LedgerMetrics.counter(
            meters, METRIC, "endpoint", "bulk_inflight", "would_apply", flag(wouldApply))
        .increment();
    return new BulkPreview(wouldApply, false, false, results, List.of(), notes);
  }

  // ---------------------------------------------------------------- shared

  /**
   * 03 §3.1: with replay on, a reference already stored answers by the match rule before anything
   * else; a match is a replay (nothing would move), a mismatch {@code TXN_IDEMPOTENCY_MISMATCH}.
   */
  private boolean replayed(Draft d, String reference, byte[] fingerprint) {
    if (replayOff) {
      return false;
    }
    Optional<String> stored = reader.replayOf(reference, fingerprint);
    stored.ifPresent(d::replayedAs);
    return stored.isPresent();
  }

  private void checkReference(String reference, @Nullable Set<String> seen) {
    if ((seen != null && seen.contains(reference)) || reader.referenceExists(reference)) {
      throw duplicateReference(reference);
    }
  }

  private boolean subtractsQueued(PreparedTransaction p, boolean sync) {
    return sync
        ? QueuedDebitRule.applies(true, false, p.allowOverdraft(), p.overdraftLimit())
        : reader.workerSubtractsQueued(p);
  }

  private static ConflictException duplicateReference(String reference) {
    return new ConflictException(
        ErrorCode.TXN_DUPLICATE_REFERENCE,
        "reference %s has already been used".formatted(reference));
  }

  /** The status a row ends in once applied (Blnk {@code normalizePreviewStatus}). */
  private static TransactionStatus finalStatus(boolean inflight) {
    return inflight ? TransactionStatus.INFLIGHT : TransactionStatus.APPLIED;
  }

  private TransactionPreview count(String endpoint, TransactionPreview preview) {
    LedgerMetrics.counter(
            meters, METRIC, "endpoint", endpoint, "would_apply", flag(preview.wouldApply()))
        .increment();
    return preview;
  }

  private static String flag(boolean value) {
    return value ? "true" : "false";
  }

  private static String tenant() {
    return TenantContext.current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }

  /** A preview under construction. */
  private static final class Draft {
    boolean wouldApply = true;
    @Nullable Rejection rejection;
    @Nullable String operation;
    @Nullable TransactionStatus status;
    @Nullable String reference;
    @Nullable String currency;
    BigInteger preciseAmount = BigInteger.ZERO;
    long precision = 1;
    List<BalanceProjection> balances = new ArrayList<>();
    final List<LegProjection> legs = new ArrayList<>();
    final List<String> notes = new ArrayList<>();

    static Draft of(NewTransaction t) {
      Draft d = new Draft();
      d.reference = t.reference();
      d.currency = t.currency();
      d.precision = Money.normalizePrecision(t.precision());
      d.status = finalStatus(t.inflight());
      return d;
    }

    void amounts(BigInteger precise, long precision) {
      this.preciseAmount = precise;
      this.precision = precision;
    }

    void reject(LedgerException e) {
      wouldApply = false;
      if (rejection == null) {
        rejection = Rejection.of(e);
      }
    }

    void replayedAs(String transactionId) {
      wouldApply = false;
      notes.add(
          ("reference %s is already recorded as %s by the same request; a real call replays it"
                  + " (Idempotent-Replayed) and moves nothing")
              .formatted(reference, transactionId));
    }

    TransactionPreview build() {
      return new TransactionPreview(
          wouldApply,
          rejection,
          operation,
          status,
          reference,
          currency,
          Money.amount(preciseAmount, precision),
          preciseAmount,
          precision,
          balances,
          legs,
          notes);
    }
  }
}
