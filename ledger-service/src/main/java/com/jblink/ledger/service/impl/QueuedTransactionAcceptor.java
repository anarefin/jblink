package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.IdempotencyMismatchException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.domain.RequestFingerprint;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Accepts a queued transaction (03 §3 step 6; TE-1, TE-2, D-13; CG-5), replacing Blnk's best-effort
 * enqueue ({@code transaction_queue.go:198-202}):
 *
 * <ol>
 *   <li>a repeated reference is answered from the stored row: the same fingerprint replays it, a
 *       different one is {@code TXN_IDEMPOTENCY_MISMATCH}; nothing is written either way;
 *   <li>{@code @indicator} parties are resolved, and created if absent (03 §3 step 3);
 *   <li>the queue copy's identity is fixed up front: a new {@code txn_} id, which the ENQUEUE event
 *       carries as its dedup key and the task as its {@code transaction_id};
 *   <li>{@link QueuedTransactionWriter} commits the QUEUED parent and the event together, and the
 *       event is delivered after the commit.
 * </ol>
 *
 * A request that fails (unknown balance, currency or precision mismatch) persists nothing.
 */
@Component
public class QueuedTransactionAcceptor {

  static final String REPLAY_METRIC = "ledger.transaction.idempotent_replay.total";
  static final String MDC_TRACE_ID = "trace_id";
  static final String MDC_SPAN_ID = "span_id";

  private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
  private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");

  private final TransactionPreparer preparer;
  private final IndicatorResolver indicators;
  private final QueuedTransactionWriter writer;
  private final IdGenerator ids;
  private final Clock clock;
  private final MeterRegistry meters;

  public QueuedTransactionAcceptor(
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      QueuedTransactionWriter writer,
      IdGenerator ids,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    this.preparer = preparer;
    this.indicators = indicators;
    this.writer = writer;
    this.ids = ids;
    this.clock = clock;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  public RecordedTransaction accept(String tenantId, NewTransaction request) {
    if (request.scheduledFor() != null) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, "scheduled transactions are not available yet");
    }
    PreparedTransaction prepared = preparer.prepare(request, TransactionStatus.QUEUED);
    byte[] fingerprint = RequestFingerprint.of(request, prepared.preciseAmount());
    Optional<RecordedTransaction> replay = replay(request.reference(), fingerprint);
    if (replay.isPresent()) {
      return replay.get();
    }

    PreparedTransaction parent =
        QueueCopies.markedAsQueuedParent(
            prepared.between(
                indicators.resolve(prepared.source(), prepared.currency(), prepared.precision()),
                indicators.resolve(
                    prepared.destination(), prepared.currency(), prepared.precision())));
    PreparedTransaction queueCopy = QueueCopies.of(parent, ids.next("txn"));
    TransactionTask task =
        new TransactionTask(
            tenantId,
            queueCopy.transactionId(),
            parent.transactionId(),
            clock.instant(),
            0,
            traceparent());
    try {
      return RecordedTransaction.created(writer.persist(parent, fingerprint, task));
    } catch (ConflictException e) {
      // TE-2c: a concurrent request with the same reference won the insert.
      if (e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
        return replay(request.reference(), fingerprint).orElseThrow(() -> e);
      }
      throw e;
    }
  }

  private Optional<RecordedTransaction> replay(String reference, byte[] fingerprint) {
    Optional<QueuedTransactionWriter.Stored> stored = writer.findByReference(reference);
    if (stored.isEmpty()) {
      return Optional.empty();
    }
    QueuedTransactionWriter.Stored row = stored.get();
    if (!row.matches(fingerprint)) {
      LedgerMetrics.counter(meters, REPLAY_METRIC, "outcome", "mismatch").increment();
      throw new IdempotencyMismatchException(row.transaction().transactionId(), reference);
    }
    LedgerMetrics.counter(meters, REPLAY_METRIC, "outcome", "replayed").increment();
    return Optional.of(RecordedTransaction.replayed(row.transaction()));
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
