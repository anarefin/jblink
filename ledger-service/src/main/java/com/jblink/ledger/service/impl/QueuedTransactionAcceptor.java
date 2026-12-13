package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.QueueBackpressure;
import com.jblink.ledger.service.config.QueuedSaveProperties;
import com.jblink.ledger.service.domain.RequestFingerprint;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Accepts a queued transaction (03 §3 step 6; TE-1, TE-2, D-13; CG-5), replacing Jblink's
 * best-effort enqueue ({@code transaction_queue.go:198-202}):
 *
 * <ol>
 *   <li>a repeated reference is answered from the stored row: the same fingerprint replays it, a
 *       different one is {@code TXN_IDEMPOTENCY_MISMATCH}; nothing is written either way;
 *   <li>{@code @indicator} parties are resolved, and created if absent (03 §3 step 3);
 *   <li>the queue copy's identity is fixed up front: a new {@code txn_} id, which the ENQUEUE event
 *       carries as its dedup key and the task as its {@code transaction_id};
 *   <li>admission (04 §7, 07 §3): backpressure or the pending quota refuse with 503 {@code
 *       QUEUE_BACKPRESSURE} before anything is written;
 *   <li>a save slot (04 §9, Jblink {@code transaction.go:44}): at most {@code
 *       ledger.queue.max-concurrent-saves} queued saves run at once in this process. A request that
 *       gets no slot within {@code save-wait-timeout} is refused with 503 {@code
 *       QUEUE_BACKPRESSURE} before any transaction row is written, and counted in {@code
 *       ledger.queue.backpressure.rejected.total{queue,reason=save_slots}}. A single transfer takes
 *       the slot before its indicator balances are resolved; a split or bulk request has resolved
 *       them already, so those may exist after the refusal;
 *   <li>{@link QueuedTransactionWriter} commits the QUEUED parent and the event together, and the
 *       event is delivered after the commit.
 * </ol>
 *
 * A request that fails (unknown balance, currency or precision mismatch) persists nothing.
 */
@Component
public class QueuedTransactionAcceptor {

  static final String MDC_TRACE_ID = "trace_id";
  static final String MDC_SPAN_ID = "span_id";
  static final String SAVE_SLOTS_MESSAGE = "queue backpressure: no free save slot";

  private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
  private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");

  private final TransactionPreparer preparer;
  private final IndicatorResolver indicators;
  private final QueuedTransactionWriter writer;
  private final TransactionReplays replays;
  private final IdGenerator ids;
  private final Clock clock;
  private final EnqueueAdmission admission;

  /** Fair, so a waiting request is not overtaken by later ones. */
  private final Semaphore saveSlots;

  private final long saveWaitNanos;
  private final MeterRegistry meters;

  @Autowired
  public QueuedTransactionAcceptor(
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      QueuedTransactionWriter writer,
      TransactionReplays replays,
      IdGenerator ids,
      Clock clock,
      EnqueueAdmission admission,
      QueuedSaveProperties saves,
      ObjectProvider<MeterRegistry> meters) {
    this(
        preparer,
        indicators,
        writer,
        replays,
        ids,
        clock,
        admission,
        saves,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  QueuedTransactionAcceptor(
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      QueuedTransactionWriter writer,
      TransactionReplays replays,
      IdGenerator ids,
      Clock clock,
      EnqueueAdmission admission,
      QueuedSaveProperties saves,
      MeterRegistry meters) {
    this.preparer = preparer;
    this.indicators = indicators;
    this.writer = writer;
    this.replays = replays;
    this.ids = ids;
    this.clock = clock;
    this.admission = admission;
    this.saveSlots = new Semaphore(saves.maxConcurrentSaves(), true);
    this.saveWaitNanos = saves.saveWaitTimeout().toNanos();
    this.meters = meters;
  }

  /**
   * Accepts {@code request}, or answers a repeated reference.
   *
   * @param idempotentReplay {@code ledger.transaction.idempotent-replay}; when off, a repeated
   *     reference is {@code TXN_DUPLICATE_REFERENCE} as in Jblink
   */
  public RecordedTransaction accept(NewTransaction request, boolean idempotentReplay) {
    PreparedTransaction prepared = preparer.prepare(request, queuedStatus(request));
    byte[] fingerprint =
        RequestFingerprint.of(request, prepared.preciseAmount(), prepared.precision());
    if (idempotentReplay) {
      Optional<RecordedTransaction> replayed =
          replays.find(request.reference(), fingerprint, false);
      if (replayed.isPresent()) {
        return replayed.get();
      }
    }
    // 04 §7, 07 §3: refused before any write, indicator balances included.
    admission.check();
    return withSaveSlot(() -> save(request, idempotentReplay, prepared, fingerprint));
  }

  private RecordedTransaction save(
      NewTransaction request,
      boolean idempotentReplay,
      PreparedTransaction prepared,
      byte[] fingerprint) {
    PreparedTransaction parent =
        QueueCopies.markedAsQueuedParent(
            prepared.between(
                indicators.resolve(prepared.source(), prepared.currency(), prepared.precision()),
                indicators.resolve(
                    prepared.destination(), prepared.currency(), prepared.precision())));
    PreparedTransaction queueCopy = QueueCopies.of(parent, ids.next("txn"));
    TransactionTask task =
        new TransactionTask(
            queueCopy.transactionId(), parent.transactionId(), clock.instant(), 0, traceparent());
    try {
      return RecordedTransaction.created(writer.persist(parent, fingerprint, task));
    } catch (ConflictException e) {
      // TE-2c: a concurrent request took the reference first; nothing of ours was written.
      if (idempotentReplay && e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
        return replays.find(request.reference(), fingerprint, false).orElseThrow(() -> e);
      }
      throw e;
    }
  }

  /**
   * Queues the legs of a split (03 §3 step 7; Jblink {@code processSplitTransactions}): each leg,
   * balances already resolved, becomes its own QUEUED row with its own task, so the worker writes
   * {@code <ref>_<n>_q} on the partition of that leg's source. All legs commit together.
   */
  public List<Transaction> acceptLegs(List<PreparedTransaction> legs) {
    admission.check();
    // All legs are one save: one slot.
    return withSaveSlot(() -> {
      List<TransactionTask> tasks =
          legs.stream()
              .map(leg ->
                  new TransactionTask(
                      ids.next("txn"), leg.transactionId(), clock.instant(), 0, traceparent()))
              .toList();
      return writer.persistLegs(legs, tasks);
    });
  }

  /**
   * Runs {@code save} holding one of the {@code max-concurrent-saves} slots (04 §9), released
   * however {@code save} ends.
   *
   * @throws ServiceUnavailableException {@code QUEUE_BACKPRESSURE} when no slot frees up within
   *     {@code save-wait-timeout}, or the wait is interrupted; {@code save} has not run
   */
  private <T> T withSaveSlot(Supplier<T> save) {
    boolean acquired;
    try {
      acquired = saveSlots.tryAcquire(saveWaitNanos, TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw refusedForSaveSlots();
    }
    if (!acquired) {
      throw refusedForSaveSlots();
    }
    try {
      return save.get();
    } finally {
      saveSlots.release();
    }
  }

  private ServiceUnavailableException refusedForSaveSlots() {
    LedgerMetrics.counter(
            meters,
            QueueBackpressure.REJECTED_METRIC,
            "queue",
            QueueBackpressure.QUEUE_TAG,
            "reason",
            "save_slots")
        .increment();
    return new ServiceUnavailableException(ErrorCode.QUEUE_BACKPRESSURE, SAVE_SLOTS_MESSAGE);
  }

  /**
   * 03 §3 step 6 (Jblink {@code setTransactionStatus}): SCHEDULED when {@code scheduled_for} is
   * set, past or future, else QUEUED. The ENQUEUE event then carries {@code scheduled_for} and the
   * relay parks the task in the delay ZSET until then (ticket 18).
   */
  public static TransactionStatus queuedStatus(NewTransaction request) {
    return request.scheduledFor() == null ? TransactionStatus.QUEUED : TransactionStatus.SCHEDULED;
  }

  /** The W3C {@code traceparent} of the current span, from the logging MDC (09 §2), if any. */
  static @Nullable String traceparent() {
    String traceId = MDC.get(MDC_TRACE_ID);
    String spanId = MDC.get(MDC_SPAN_ID);
    if (traceId == null
        || spanId == null
        || !TRACE_ID.matcher(traceId).matches()
        || !SPAN_ID.matcher(spanId).matches()) {
      return null;
    }
    return "00-" + traceId + "-" + spanId + "-01";
  }
}
