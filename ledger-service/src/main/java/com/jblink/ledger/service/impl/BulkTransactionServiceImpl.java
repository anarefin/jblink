package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.RateLimitedException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.AtomicBatchMarks;
import com.jblink.ledger.service.BulkTransactionService;
import com.jblink.ledger.service.config.BulkProperties;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * {@code POST /transactions/bulk} (03 §11; Blnk {@code CreateBulkTransactions}, {@code
 * processBulkTransactions}). Every item is recorded as {@code POST /transactions} records it, with
 * {@code parent_transaction} = the batch id and {@code meta_data.sequence} = its 1-based position:
 * with {@code skip_queue} through {@link TransactionApplier} (balance locks, reference, currency,
 * precision and funds checks), otherwise as a QUEUED row with its ENQUEUE event; a split item as
 * one such item per leg. A failing item stops the batch; an atomic batch is then rolled back by
 * {@link BatchRollback}.
 *
 * <p>{@code run_async} batches run on virtual threads, at most {@code
 * ledger.bulk.async-max-concurrent} per node (04 §9); the tenant is bound again in the task. Not
 * {@code @Transactional}: each item commits on its own, as a single transaction does.
 */
@Service
public class BulkTransactionServiceImpl implements BulkTransactionService, DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(BulkTransactionServiceImpl.class);

  static final String BULK_METRIC = "ledger.bulk.total";
  static final String SEQUENCE = "sequence";
  static final String RATE_LIMITED = "too many async bulk operations in progress, try again later";

  private final TransactionPreparer preparer;
  private final IndicatorResolver indicators;
  private final TransactionApplier applier;
  private final QueuedTransactionAcceptor queued;
  private final BatchRollback rollback;
  private final AtomicBatches batches;
  private final AtomicBatchMarks marks;
  private final EnqueueAdmission admission;
  private final IdGenerator ids;
  private final SplitLegs splitLegs;
  private final BulkProperties properties;
  private final Semaphore asyncSlots;
  private final ExecutorService async = Executors.newVirtualThreadPerTaskExecutor();
  private final MeterRegistry meters;

  public BulkTransactionServiceImpl(
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      TransactionApplier applier,
      QueuedTransactionAcceptor queued,
      BatchRollback rollback,
      AtomicBatches batches,
      AtomicBatchMarks marks,
      EnqueueAdmission admission,
      IdGenerator ids,
      SplitLegs splitLegs,
      BulkProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    this.preparer = preparer;
    this.indicators = indicators;
    this.applier = applier;
    this.queued = queued;
    this.rollback = rollback;
    this.batches = batches;
    this.marks = marks;
    this.admission = admission;
    this.ids = ids;
    this.splitLegs = splitLegs;
    this.properties = properties;
    this.asyncSlots = new Semaphore(properties.asyncMaxConcurrent());
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public BulkResult submit(NewBulkTransaction request) {
    String tenant = tenant();
    int size = request.transactions().size();
    if (size == 0) {
      throw new ValidationException(ErrorCode.TXN_BULK_EMPTY, "transactions cannot be empty");
    }
    if (size > properties.maxItems()) {
      throw new ValidationException(
          ErrorCode.TXN_BULK_LIMIT_EXCEEDED,
          "too many transactions; max is " + properties.maxItems());
    }
    if (request.legs() > properties.maxLegs()) {
      throw new ValidationException(ErrorCode.TXN_BULK_LIMIT_EXCEEDED, properties.tooManyLegs());
    }
    if (hasQueuedItem(request)) {
      // 04 §7, 07 §3: refused before anything is written or a background batch starts; each
      // queued item is admitted again as it is queued.
      admission.check();
    }
    String batchId = ids.next(BulkBatches.PREFIX);
    if (!request.runAsync()) {
      BulkResult result = process(tenant, batchId, request);
      count(result.status());
      return result;
    }
    if (!asyncSlots.tryAcquire()) {
      throw new RateLimitedException(RATE_LIMITED);
    }
    @Nullable Map<String, String> mdc = MDC.getCopyOfContextMap();
    try {
      async.execute(() -> {
        try {
          if (mdc != null) {
            MDC.setContextMap(mdc);
          }
          TenantContext.callAs(
              tenant,
              () -> {
                runAsync(tenant, batchId, request);
                return null;
              });
        } finally {
          MDC.clear();
          asyncSlots.release();
        }
      });
    } catch (RuntimeException e) {
      asyncSlots.release();
      throw e;
    }
    log.info("started async bulk batch {} with {} transactions", batchId, size);
    return new BulkResult(batchId, BulkResult.PROCESSING, 0, null);
  }

  /** The background half of {@code run_async} (Blnk's goroutine): process, then report. */
  private void runAsync(String tenant, String batchId, NewBulkTransaction request) {
    try {
      // BK-6 (Blnk trackQueuedAtomicBatch): the queued items of an atomic batch are still queued
      // when it returns, so the worker reports the batch once they have all landed.
      boolean tracked = request.atomic() && hasQueuedItem(request);
      if (tracked) {
        marks.track(tenant, batchId, request.transactions().size());
      }
      BulkResult result = process(tenant, batchId, request);
      count(result.status());
      BulkResult.Failure failure = result.failure();
      if (failure != null) {
        rollback.report(batchId, failure.message());
      } else if (tracked) {
        // Its queued items may all have landed before the last (sync) item was recorded.
        batches.reportIfLanded(tenant, batchId, null, request.inflight());
        log.info("queued async bulk batch {}", batchId);
      } else {
        rollback.publish(batchId, result.status(), result.transactionCount(), null);
      }
    } catch (RuntimeException e) {
      log.error("async bulk batch {} failed", batchId, e);
      rollback.report(batchId, ErrorEnvelope.INTERNAL_MESSAGE);
    }
  }

  private static boolean hasQueuedItem(NewBulkTransaction request) {
    return request.transactions().stream().anyMatch(t -> !(t.skipQueue() || request.skipQueue()));
  }

  /** BK-3: the items in request order; the first failure stops the batch (BK-4, BK-5). */
  private BulkResult process(String tenant, String batchId, NewBulkTransaction request) {
    List<NewTransaction> items = request.transactions();
    for (int i = 0; i < items.size(); i++) {
      NewTransaction item = item(items.get(i), i, request);
      NewSplitTransaction split = request.split(i);
      @Nullable NewSplitTransaction splitItem =
          split == null
              ? null
              : new NewSplitTransaction(item, split.sources(), split.destinations());
      try {
        if (request.atomic()) {
          // BK-4: once the batch has failed (a worker rejected one of its queued items), no item
          // lands, sync or queued; the batch lock orders this against the worker.
          batches.guard(
              tenant,
              batchId,
              () -> {
                record(tenant, batchId, item, splitItem);
                return null;
              });
        } else {
          record(tenant, batchId, item, splitItem);
        }
      } catch (RuntimeException e) {
        return failed(tenant, batchId, request, i, item, e);
      }
    }
    if (request.atomic() && marks.isFailed(tenant, batchId)) {
      // A worker rejected a queued item after the last item was recorded: the batch failed.
      return failed(
          tenant, batchId, request, ErrorCode.TXN_VALIDATION_ERROR, BulkBatches.BATCH_FAILED);
    }
    log.info("completed bulk batch {} with {} transactions", batchId, items.size());
    return new BulkResult(
        batchId, request.inflight() ? BulkResult.INFLIGHT : BulkResult.APPLIED, items.size(), null);
  }

  /**
   * BK-1, BK-2: the top-level {@code inflight} and {@code skip_queue} flags, when set, apply to
   * every item; {@code atomic} is the batch's own flag and is set on every item; {@code
   * meta_data.sequence = i+1}.
   */
  static NewTransaction item(NewTransaction t, int index, NewBulkTransaction batch) {
    Map<String, Object> metaData = new LinkedHashMap<>(t.metaData());
    metaData.put(SEQUENCE, index + 1);
    return new NewTransaction(
        t.amount(),
        t.preciseAmount(),
        t.precision(),
        t.reference(),
        t.description(),
        t.currency(),
        t.source(),
        t.destination(),
        t.allowOverdraft(),
        t.overdraftLimit(),
        t.inflight() || batch.inflight(),
        batch.atomic(),
        t.skipQueue() || batch.skipQueue(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        metaData);
  }

  /**
   * One item, as {@code POST /transactions} records it but without replay, under the batch: a split
   * item (Blnk {@code QueueTransaction}) as one item per leg.
   */
  private void record(
      String tenant, String batchId, NewTransaction item, @Nullable NewSplitTransaction split) {
    TransactionStatus status =
        item.skipQueue()
            ? (item.inflight() ? TransactionStatus.INFLIGHT : TransactionStatus.APPLIED)
            : QueuedTransactionAcceptor.queuedStatus(item);
    PreparedTransaction prepared = preparer.prepare(item, status);
    List<PreparedTransaction> rows;
    if (split == null) {
      rows = List.of(inBatch(prepared, batchId));
    } else {
      // As in a split, the queued legs share the original's metadata (QUEUED_PARENT_TRANSACTION).
      PreparedTransaction original =
          item.skipQueue() ? prepared : QueueCopies.markedAsQueuedParent(prepared);
      rows = splitLegs.rows(original, split).stream().map(leg -> inBatch(leg, batchId)).toList();
    }
    if (item.skipQueue()) {
      for (PreparedTransaction row : rows) {
        // 03 §4 step 11: a zero-amount leg on the direct path is dropped, not persisted.
        if (split != null && row.preciseAmount().signum() == 0) {
          continue;
        }
        applier.apply(tenant, resolve(row), TransactionApplier.Path.SYNC);
        countRow(row.status());
      }
      if (item.atomic()) {
        // BK-6: counted once applied, so a failing sync item never completes a tracked batch.
        marks.register(tenant, batchId, List.of());
      }
    } else {
      List<PreparedTransaction> resolved = new ArrayList<>(rows.size());
      for (PreparedTransaction row : rows) {
        PreparedTransaction r = resolve(row);
        resolved.add(split == null ? QueueCopies.markedAsQueuedParent(r) : r);
      }
      if (item.atomic()) {
        // BK-6: registered before it is enqueued, so it cannot land before the batch knows it.
        marks.register(
            tenant, batchId, resolved.stream().map(PreparedTransaction::transactionId).toList());
      }
      // QUEUED rows with their own ENQUEUE events and no fingerprint (03 §3.1), in one database
      // transaction; the worker applies each on its own.
      queued.acceptLegs(tenant, resolved);
      resolved.forEach(r -> countRow(r.status()));
    }
  }

  /** The row with both balances resolved (indicators, 03 §3 step 3), never one balance twice. */
  private PreparedTransaction resolve(PreparedTransaction row) {
    PreparedTransaction resolved =
        row.between(
            indicators.resolve(row.source(), row.currency(), row.precision()),
            indicators.resolve(row.destination(), row.currency(), row.precision()));
    if (resolved.source().equals(resolved.destination())) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, SplitTransactionServiceImpl.SAME_BALANCE);
    }
    return resolved;
  }

  private void countRow(TransactionStatus status) {
    LedgerMetrics.counter(meters, TransactionServiceImpl.TOTAL_METRIC, "status", status.name())
        .increment();
  }

  private BulkResult failed(
      String tenant,
      String batchId,
      NewBulkTransaction request,
      int index,
      NewTransaction item,
      RuntimeException e) {
    ErrorCode code;
    String cause;
    if (e instanceof LedgerException le) {
      code = le.code();
      cause = ErrorEnvelope.clientMessage(le);
      LedgerMetrics.counter(meters, TransactionServiceImpl.REJECTED_METRIC, "reason", code.name())
          .increment();
    } else {
      log.error("bulk batch {} item {} failed", batchId, index, e);
      code = ErrorCode.GEN_INTERNAL;
      cause = ErrorEnvelope.INTERNAL_MESSAGE;
    }
    // Blnk names the item by its 0-based index, as the request validation does.
    String error =
        "failed to queue transactions[%d] (Reference: %s, Source: %s, Destination: %s): %s"
            .formatted(index, item.reference(), item.source(), item.destination(), cause);
    log.info("bulk batch {} failed at item {} with {}", batchId, index, code);
    return failed(tenant, batchId, request, code, error);
  }

  /** The batch failed with {@code error}: an atomic one is rolled back first (BK-4, BK-5). */
  private BulkResult failed(
      String tenant, String batchId, NewBulkTransaction request, ErrorCode code, String error) {
    String message;
    if (request.atomic()) {
      BatchRollback.Result reversed = rollback.rollBack(tenant, batchId);
      message =
          BulkBatches.atomicFailure(
              error, request.inflight(), reversed.refunded(), reversed.voided(), reversed.error());
      log.info(
          "rolled back atomic bulk batch {}: {} refunded, {} voided, complete={}",
          batchId,
          reversed.refunded(),
          reversed.voided(),
          reversed.error() == null);
    } else {
      message = BulkBatches.nonAtomicFailure(error);
    }
    return BulkResult.failed(batchId, new BulkResult.Failure(code, message));
  }

  /** {@code t} as an item of {@code batchId} ({@code parent_transaction}, BK-1). */
  private static PreparedTransaction inBatch(PreparedTransaction t, String batchId) {
    return new PreparedTransaction(
        t.transactionId(),
        batchId,
        t.reference(),
        t.amount(),
        t.preciseAmount(),
        t.precision(),
        t.currency(),
        t.description(),
        t.source(),
        t.destination(),
        t.allowOverdraft(),
        t.overdraftLimit(),
        t.inflight(),
        t.atomic(),
        t.skipQueue(),
        t.status(),
        t.hash(),
        t.createdAt(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        t.metaData());
  }

  private void count(String status) {
    LedgerMetrics.counter(meters, BULK_METRIC, "status", status).increment();
  }

  /** Stops taking async batches and gives running ones a moment to finish. */
  @Override
  public void destroy() throws InterruptedException {
    async.shutdown();
    if (!async.awaitTermination(10, TimeUnit.SECONDS)) {
      log.warn("async bulk batches still running at shutdown");
      async.shutdownNow();
    }
  }

  private static String tenant() {
    return TenantContext.current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }
}
