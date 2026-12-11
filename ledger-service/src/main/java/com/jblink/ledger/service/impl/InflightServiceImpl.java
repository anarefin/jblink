package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.InflightActionQueue;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.domain.InflightSettlement;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionResult;
import com.jblink.ledger.service.model.InflightActionTask;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.math.BigInteger;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Inflight commit and void (03 §7; Jblink {@code transaction_inflight.go}). Not {@code
 * Transactional}: each leg is settled in its own database transaction ({@link
 * InflightActionWriter}) while this class holds, in this order, the leg's action lock {@code
 * inflight-action} (04 §2, which serializes actions on one hold, so repeats with one reference
 * apply once) and the multi-lock on both its balances (CG-1). Locks are released after the commit.
 *
 * <p>An action addresses every INFLIGHT leg of its target (IF-5, 03 §5): the hold itself, a queued
 * hold's queue copy, or a split's legs. Queued actions (IF-7) are pre-validated, then put on {@code
 * ledger:q:inflight-commit}; the worker runs them through {@link #runQueued}.
 */
@Service
public class InflightServiceImpl implements InflightService {

  static final String COMMIT_METRIC = "ledger.inflight.commit.total";
  static final String VOID_METRIC = "ledger.inflight.void.total";
  static final String TIMER_METRIC = "ledger.inflight.timer.total";
  static final String MANUAL_PENDING = "a queued commit or void is pending on this hold";
  static final String ALREADY_QUEUED = "a commit or void is already queued for this transaction";

  private static final Logger log = LoggerFactory.getLogger(InflightServiceImpl.class);

  private final InflightLegs legs;
  private final InflightActionWriter writer;
  private final BalanceLocker locker;
  private final ObjectProvider<InflightActionQueue> queue;
  private final TransactionProperties properties;
  private final IdGenerator ids;
  private final Clock clock;
  private final MeterRegistry meters;
  private final HotBalanceLocks hotLocks;

  public InflightServiceImpl(
      InflightLegs legs,
      InflightActionWriter writer,
      BalanceLocker locker,
      ObjectProvider<InflightActionQueue> queue,
      TransactionProperties properties,
      IdGenerator ids,
      Clock clock,
      ObjectProvider<MeterRegistry> meters,
      HotBalanceLocks hotLocks) {
    this.hotLocks = hotLocks;
    this.legs = legs;
    this.writer = writer;
    this.locker = locker;
    this.queue = queue;
    this.properties = properties;
    this.ids = ids;
    this.clock = clock;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public InflightActionResult act(InflightActionRequest request) {
    String tenant = TenantContext.require();
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, request.transactionId());
    try {
      List<InflightLegs.Leg> found = legs.of(request.transactionId());
      return request.skipQueue() ? actNow(tenant, request, found) : enqueue(tenant, request, found);
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }

  /** IF-9: settle every leg now; the answer is the first leg's child. */
  private InflightActionResult actNow(
      String tenant, InflightActionRequest request, List<InflightLegs.Leg> found) {
    Transaction first =
        settleEachNow(
            request,
            found,
            (leg, requested, childReference) ->
                settleLeg(tenant, leg.row(), request.action(), requested, childReference, true));
    return InflightActionResult.applied(first);
  }

  /** Settles one leg with its requested amount and child reference; returns what it answers. */
  @FunctionalInterface
  interface LegSettler<T> {
    T settle(InflightLegs.Leg leg, @Nullable BigInteger requested, @Nullable String childReference);
  }

  /**
   * IF-9 on the sync path, shared with the dry run: every leg in order, each with its own requested
   * amount (IF-5) and child reference. One hold: its error is the answer. Several legs: a leg
   * already final is skipped, any other error is the answer; when every leg was final, the first
   * such error is.
   *
   * @return the first leg's answer
   */
  static <T> T settleEachNow(
      InflightActionRequest request, List<InflightLegs.Leg> found, LegSettler<T> settler) {
    T first = null;
    LedgerException firstError = null;
    for (InflightLegs.Leg leg : found) {
      String childReference =
          InflightKeys.childReference(
              leg.row().transactionId(), request.action(), request.reference(), null, found.size());
      try {
        T answer =
            settler.settle(
                leg,
                InflightLegs.requested(
                    leg.row(), request.action(), request.amount(), request.preciseAmount()),
                childReference);
        if (first == null) {
          first = answer;
        }
      } catch (LedgerException e) {
        if (found.size() == 1 || !terminal(e)) {
          throw e;
        }
        if (firstError == null) {
          firstError = e;
        }
      }
    }
    if (first == null) {
      throw firstError == null
          ? new ValidationException(ErrorCode.TXN_NOT_INFLIGHT, InflightSettlement.NOT_INFLIGHT)
          : firstError;
    }
    return first;
  }

  /**
   * IF-7 (Jblink {@code QueueInflightAction}): an action whose reference already settled every leg
   * is answered with the earlier child; otherwise it is checked against what the legs still hold
   * and enqueued, one pending action per transaction.
   */
  private InflightActionResult enqueue(
      String tenant, InflightActionRequest request, List<InflightLegs.Leg> found) {
    InflightLegs.Leg representative = found.getFirst();
    BigInteger requested =
        InflightLegs.requested(
            representative.row(), request.action(), request.amount(), request.preciseAmount());
    String reference = request.reference();
    if (reference != null) {
      Optional<Transaction> replayed = replayAll(legs, request, reference, found);
      if (replayed.isPresent()) {
        return InflightActionResult.applied(replayed.get());
      }
    }
    preValidate(request.action(), requested, found);
    InflightActionTask task =
        new InflightActionTask(
            tenant,
            request.transactionId(),
            request.action(),
            // IF-5: the worker converts amount at each leg's precision, as actNow does.
            request.action() == InflightAction.COMMIT ? request.preciseAmount() : null,
            request.action() == InflightAction.COMMIT && request.preciseAmount() == null
                ? request.amount()
                : null,
            reference,
            reference == null ? ids.next("act") : reference,
            clock.instant());
    if (!queue.getObject().enqueue(task)) {
      throw new ConflictException(ErrorCode.GEN_CONFLICT, ALREADY_QUEUED);
    }
    Transaction hold =
        TransactionRows.toModel(TransactionRows.toEntity(representative.row()), false);
    if (!hold.transactionId().equals(request.transactionId())) {
      // A parent (queued hold, split): answered as Jblink does, as its first leg under its own id.
      hold = withId(hold, request.transactionId());
    }
    return InflightActionResult.queued(hold);
  }

  /**
   * The earlier children of {@code reference} on every leg, if it settled them all (IF-8); each
   * leg's requested amount at its own precision (IF-5). Shared with the dry run.
   */
  static Optional<Transaction> replayAll(
      InflightLegs legs,
      InflightActionRequest request,
      String reference,
      List<InflightLegs.Leg> found) {
    Transaction first = null;
    for (InflightLegs.Leg leg : found) {
      String childReference =
          InflightKeys.childReference(
              leg.row().transactionId(), request.action(), reference, null, found.size());
      Optional<Transaction> child =
          legs.replay(
              Objects.requireNonNull(childReference),
              leg.row().transactionId(),
              request.action(),
              InflightLegs.requested(
                  leg.row(), request.action(), request.amount(), request.preciseAmount()));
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
   * Jblink {@code preValidateInflightAction}: one hold gets the full checks; for several legs, at
   * least one must still hold something.
   */
  static void preValidate(
      InflightAction action, @Nullable BigInteger requested, List<InflightLegs.Leg> found) {
    if (found.size() == 1) {
      InflightLegs.Leg leg = found.getFirst();
      if (leg.voided()) {
        throw new ConflictException(
            ErrorCode.TXN_ALREADY_VOIDED, InflightSettlement.ALREADY_VOIDED);
      }
      if (action == InflightAction.COMMIT) {
        InflightSettlement.commitAmount(
            leg.row().preciseAmount(),
            leg.remaining(),
            requested,
            leg.row().currency(),
            leg.row().precision());
      } else {
        InflightSettlement.voidAmount(leg.remaining());
      }
      return;
    }
    if (found.stream().allMatch(InflightLegs.Leg::voided)) {
      throw new ConflictException(ErrorCode.TXN_ALREADY_VOIDED, InflightSettlement.ALREADY_VOIDED);
    }
    if (found.stream().noneMatch(l -> !l.voided() && l.remaining().signum() > 0)) {
      throw new ConflictException(
          ErrorCode.TXN_ALREADY_COMMITTED,
          action == InflightAction.COMMIT
              ? InflightSettlement.ALREADY_COMMITTED
              : InflightSettlement.VOID_ALREADY_COMMITTED);
    }
  }

  @Override
  public TaskOutcome runQueued(InflightActionTask task) {
    return TenantContext.callAs(task.tenantId(), () -> runBound(task));
  }

  private TaskOutcome runBound(InflightActionTask task) {
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, task.transactionId());
    try {
      List<InflightLegs.Leg> found;
      try {
        found = legs.of(task.transactionId());
      } catch (NotFoundException | ValidationException e) {
        return TaskOutcome.alreadyProcessed();
      }
      Transaction first = null;
      RuntimeException transientFailure = null;
      int skipped = 0;
      for (InflightLegs.Leg leg : found) {
        String childReference =
            InflightKeys.childReference(
                leg.row().transactionId(),
                task.action(),
                task.reference(),
                task.actionId(),
                found.size());
        try {
          Transaction child =
              settleLeg(
                  task.tenantId(),
                  leg.row(),
                  task.action(),
                  InflightLegs.requested(
                      leg.row(), task.action(), task.amount(), task.preciseAmount()),
                  childReference,
                  false);
          if (first == null) {
            first = child;
          }
        } catch (LedgerException e) {
          if (!terminal(e)) {
            transientFailure = e;
          } else {
            skipped++;
            log.debug("inflight leg already final; skipped ({})", e.code());
          }
        } catch (RuntimeException e) {
          transientFailure = e;
        }
      }
      if (transientFailure != null) {
        return TaskOutcome.failed(transientFailure);
      }
      log.info(
          "inflight {} processed: {} legs, {} skipped",
          task.action().wire(),
          found.size(),
          skipped);
      return first == null ? TaskOutcome.alreadyProcessed() : TaskOutcome.applied(first);
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }

  @Override
  public TaskOutcome runTimer(InflightTimer timer) {
    return TenantContext.callAs(timer.tenantId(), () -> runTimerBound(timer));
  }

  /**
   * IF-11 (Jblink {@code processInflightExpiry}): settles every leg the timer names through {@link
   * #settleLeg}, the path of a manual action, so the action lock and the re-check under the balance
   * locks make a timer and a manual action on one hold apply once; the loser sees the leg settled.
   * While a manual queued action is pending on the hold the timer steps back (FAILED, redelivered
   * later), so the action the client was told is queued applies first.
   */
  private TaskOutcome runTimerBound(InflightTimer timer) {
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, timer.transactionId());
    try {
      TaskOutcome outcome = settleTimer(timer);
      String result =
          switch (outcome.kind()) {
            case APPLIED -> "applied";
            case ALREADY_PROCESSED -> "already_processed";
            case FAILED -> "retry";
          };
      LedgerMetrics.counter(meters, TIMER_METRIC, "action", timer.action().wire(), "result", result)
          .increment();
      log.info("inflight {} timer processed: {}", timer.action().wire(), result);
      return outcome;
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }

  private TaskOutcome settleTimer(InflightTimer timer) {
    List<InflightLegs.Leg> found;
    try {
      found = legs.of(timer.transactionId());
    } catch (NotFoundException | ValidationException e) {
      return TaskOutcome.alreadyProcessed();
    }
    InflightActionQueue actions = queue.getIfAvailable();
    if (actions != null) {
      for (InflightLegs.Leg leg : found) {
        for (String target : legs.actionTargets(leg.row())) {
          if (actions.pending(timer.tenantId(), target)) {
            return TaskOutcome.failed(
                new ConflictException(ErrorCode.GEN_CONFLICT, MANUAL_PENDING));
          }
        }
      }
    }
    Transaction first = null;
    RuntimeException transientFailure = null;
    for (InflightLegs.Leg leg : found) {
      String legId = leg.row().transactionId();
      String childReference = timer.childReference(legId);
      try {
        if (legs.replay(childReference, legId, timer.action(), null).isPresent()) {
          continue;
        }
        Transaction child =
            settleLeg(timer.tenantId(), leg.row(), timer.action(), null, childReference, false);
        if (first == null) {
          first = child;
        }
      } catch (LedgerException e) {
        if (!terminal(e)) {
          transientFailure = e;
        }
      } catch (RuntimeException e) {
        transientFailure = e;
      }
    }
    if (transientFailure != null) {
      return TaskOutcome.failed(transientFailure);
    }
    return first == null ? TaskOutcome.alreadyProcessed() : TaskOutcome.applied(first);
  }

  /** Failures that settle the question for a leg: retrying the same action cannot succeed. */
  static boolean terminal(LedgerException e) {
    return switch (e.code()) {
      case TXN_DUPLICATE_REFERENCE,
          TXN_ALREADY_COMMITTED,
          TXN_ALREADY_VOIDED,
          TXN_NOT_INFLIGHT,
          TXN_NOT_FOUND,
          TXN_INVALID_AMOUNT,
          TXN_COMMIT_AMOUNT_EXCEEDED,
          TXN_INSUFFICIENT_FUNDS ->
          true;
      default -> false;
    };
  }

  /**
   * One leg under its action lock and balance locks; a replayed child is returned as it is. A
   * reference taken concurrently (the unique index decided) is answered by the replay rule.
   */
  private Transaction settleLeg(
      String tenant,
      PreparedTransaction leg,
      InflightAction action,
      @Nullable BigInteger requested,
      @Nullable String childReference,
      boolean skipQueue) {
    try (BalanceLocker.Held actionLock =
            acquire(List.of(InflightKeys.lock(tenant, leg.transactionId())));
        BalanceLocker.Held balanceLocks =
            // Jledger 14 (D-114): a hot balance is locked on the shard the writer starts on.
            acquire(
                hotLocks.keys(
                    tenant, leg.transactionId(), List.of(leg.source(), leg.destination())))) {
      InflightActionWriter.Settled settled;
      try {
        settled = writer.settle(leg, action, requested, childReference, skipQueue);
      } catch (ConflictException e) {
        if (childReference != null && e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
          return legs.replay(childReference, leg.transactionId(), action, requested)
              .orElseThrow(() -> e);
        }
        throw e;
      }
      if (!settled.replayed()) {
        LedgerMetrics.counter(meters, action == InflightAction.COMMIT ? COMMIT_METRIC : VOID_METRIC)
            .increment();
      }
      return settled.child();
    }
  }

  private BalanceLocker.Held acquire(List<String> keys) {
    long started = System.nanoTime();
    BalanceLocker.Held held;
    try {
      held = locker.tryAcquire(keys, properties.lockWaitTimeout(), properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw locked(e);
    } finally {
      LedgerMetrics.timer(meters, TransactionApplier.LOCK_WAIT_METRIC, "path", "inflight")
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
    }
    if (held == null) {
      throw locked(null);
    }
    return held;
  }

  private ResourceLockedException locked(@Nullable InterruptedException cause) {
    LedgerMetrics.counter(meters, TransactionApplier.LOCK_FAILED_METRIC, "path", "inflight")
        .increment();
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, TransactionApplier.LOCK_FAILED_MESSAGE, null, cause);
  }

  private static Transaction withId(Transaction t, String transactionId) {
    return new Transaction(
        transactionId,
        t.parentTransaction(),
        t.amount(),
        t.amountString(),
        t.preciseAmount(),
        t.precision(),
        t.overdraftLimit(),
        t.source(),
        t.destination(),
        t.reference(),
        t.currency(),
        t.description(),
        t.status(),
        t.hash(),
        t.allowOverdraft(),
        t.inflight(),
        t.skipQueue(),
        t.atomic(),
        t.createdAt(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        t.metaData());
  }
}
