package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.persistence.repository.BulkBatchRepository;
import com.jblink.ledger.service.AtomicBatchMarks;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.RefundService;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.RefundRequest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * Reverses what an atomic batch or split applied (03 §11 BK-4, §5; Blnk {@code
 * rollbackBatchTransactions}, {@code rollBackQueuedAtomicBatch}): an APPLIED item is refunded and
 * an INFLIGHT item voided, both synchronously through {@link RefundService} and {@link
 * InflightService}, so the balances are back when it returns. A queued item is reversed through its
 * queue copy; one the worker has not applied yet is left to it, and it rejects the item because the
 * batch is marked failed first. Every pass can run again: an item already refunded or voided is
 * counted, not reversed twice (the void reference is derived from the batch id).
 */
@Component
public class BatchRollback {

  private static final Logger log = LoggerFactory.getLogger(BatchRollback.class);

  static final String ROLLBACK_METRIC = "ledger.bulk.rollback.total";

  /** What a pass reversed; {@code error} joins the reversals that failed. */
  public record Result(int refunded, int voided, @Nullable String error) {}

  private final BatchItems items;
  private final RefundService refunds;
  private final InflightService inflight;
  private final AtomicBatchMarks marks;
  private final BalanceLocker locker;
  private final TransactionProperties properties;
  private final BulkEventWriter events;
  private final MeterRegistry meters;

  public BatchRollback(
      BatchItems items,
      RefundService refunds,
      InflightService inflight,
      AtomicBatchMarks marks,
      BalanceLocker locker,
      TransactionProperties properties,
      BulkEventWriter events,
      ObjectProvider<MeterRegistry> meters) {
    this.items = items;
    this.refunds = refunds;
    this.inflight = inflight;
    this.marks = marks;
    this.locker = locker;
    this.properties = properties;
    this.events = events;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  /**
   * Fails batch {@code batchId} of the bound tenant and reverses every item it applied. The mark is
   * saved first, so no queued item is applied after it; the reversal then runs under the batch
   * lock, which a worker holds while it applies an item, so it sees every item applied before the
   * mark.
   */
  public Result rollBack(String tenantId, String batchId) {
    boolean marked = mark(tenantId, batchId);
    try (BalanceLocker.Held held = acquire(tenantId, batchId)) {
      // Fail closed: what this request applied is reversed even when the mark was not saved, and
      // the result then says the rollback is incomplete, since queued items may still land.
      Result result = reverseBatch(batchId);
      if (!marked) {
        String unmarked = MARK_FAILED + "; queued transactions of this batch may still be applied";
        return new Result(
            result.refunded(),
            result.voided(),
            result.error() == null ? unmarked : result.error() + "; " + unmarked);
      }
      if (result.error() == null) {
        marks.markRolledBack(tenantId, batchId);
      }
      return result;
    } catch (LedgerException e) {
      return new Result(0, 0, marked ? e.getMessage() : MARK_FAILED + "; " + e.getMessage());
    }
  }

  static final String MARK_FAILED = "the batch could not be marked as failed";

  private static final int MARK_ATTEMPTS = 3;

  /** Saves the failed mark, retrying a few times; {@code false} when it could not be saved. */
  private boolean mark(String tenantId, String batchId) {
    for (int attempt = 1; attempt <= MARK_ATTEMPTS; attempt++) {
      try {
        marks.markFailed(tenantId, batchId);
        return true;
      } catch (RuntimeException e) {
        log.error(
            "failed to mark atomic batch {} as failed (attempt {} of {})",
            batchId,
            attempt,
            MARK_ATTEMPTS,
            e);
      }
    }
    return false;
  }

  /**
   * After a worker rejected a queued item of atomic batch {@code batchId} (Blnk {@code
   * failQueuedAtomicBatch}): reverses the batch unless an earlier pass completed, and then reports
   * it once with {@code bulk_transaction.failed}. The batch is already marked failed.
   *
   * @throws LedgerException when part of the reversal failed; the caller retries the rejection,
   *     whose next pass finishes it
   */
  public void afterRejection(String tenantId, String batchId, String reason, boolean inflight) {
    if (marks.isRolledBack(tenantId, batchId)) {
      return;
    }
    try (BalanceLocker.Held held = acquire(tenantId, batchId)) {
      if (marks.isRolledBack(tenantId, batchId)) {
        return;
      }
      Result result = reverseBatch(batchId);
      if (result.error() != null) {
        throw new ConflictException(
            ErrorCode.GEN_CONFLICT,
            "failed to roll back atomic batch %s: %s".formatted(batchId, result.error()));
      }
      if (marks.markRolledBack(tenantId, batchId)) {
        log.info(
            "rolled back queued atomic batch {}: {} refunded, {} voided",
            batchId,
            result.refunded(),
            result.voided());
        report(
            batchId,
            BulkBatches.atomicFailure(reason, inflight, result.refunded(), result.voided(), null));
      }
    }
  }

  /**
   * Refunds {@code applied} and voids {@code held}, in order (the legs of an atomic split, 03 §5).
   */
  public Result reverse(List<String> applied, List<String> held, String actionId) {
    List<String> errors = new ArrayList<>();
    int refunded = 0;
    int voided = 0;
    for (String id : applied) {
      refunded += refund(id, errors);
    }
    for (String id : held) {
      voided += voidHold(id, actionId, errors);
    }
    return new Result(refunded, voided, errors.isEmpty() ? null : String.join("; ", errors));
  }

  /** Writes {@code bulk_transaction.failed} for {@code batchId}, once. */
  public void report(String batchId, String error) {
    publish(batchId, BulkResult.FAILED, 0, error);
  }

  /** Writes the {@code bulk_transaction.<status>} row; a repeated one is dropped (dedup key). */
  public void publish(String batchId, String status, int transactionCount, @Nullable String error) {
    try {
      events.write(batchId, status, transactionCount, error);
    } catch (DataIntegrityViolationException duplicate) {
      log.info("batch {} already reported as {}", batchId, status);
    }
  }

  private Result reverseBatch(String batchId) {
    List<String> applied = new ArrayList<>();
    List<String> held = new ArrayList<>();
    for (BulkBatchRepository.Item item : items.of(batchId)) {
      String effective = effectiveStatus(item);
      if (TransactionStatus.APPLIED.name().equals(effective)) {
        applied.add(item.transactionId());
      } else if (TransactionStatus.INFLIGHT.name().equals(effective)) {
        held.add(item.transactionId());
      }
    }
    return reverse(applied, held, batchId);
  }

  /** The item's own status, or for a queued item that of its queue copy (none yet: null). */
  private static @Nullable String effectiveStatus(BulkBatchRepository.Item item) {
    String status = item.status();
    if (TransactionStatus.QUEUED.name().equals(status)
        || TransactionStatus.SCHEDULED.name().equals(status)) {
      return item.copyStatus();
    }
    return status;
  }

  private int refund(String id, List<String> errors) {
    try {
      refunds.refund(new RefundRequest(id, true, null, Map.of(), false));
      count("refund");
      return 1;
    } catch (LedgerException e) {
      if (e.code() == ErrorCode.TXN_ALREADY_REFUNDED) {
        return 1;
      }
      errors.add(e.getMessage());
    } catch (RuntimeException e) {
      log.error("refund of {} failed during a rollback", id, e);
      errors.add("refund of %s failed".formatted(id));
    }
    return 0;
  }

  private int voidHold(String id, String actionId, List<String> errors) {
    try {
      inflight.act(
          new InflightActionRequest(
              id,
              InflightAction.VOID,
              null,
              null,
              InflightKeys.deterministic(id, InflightAction.VOID, actionId),
              true));
      count("void");
      return 1;
    } catch (LedgerException e) {
      if (e.code() == ErrorCode.TXN_ALREADY_VOIDED) {
        return 1;
      }
      errors.add(e.getMessage());
    } catch (RuntimeException e) {
      log.error("void of {} failed during a rollback", id, e);
      errors.add("void of %s failed".formatted(id));
    }
    return 0;
  }

  private void count(String action) {
    LedgerMetrics.counter(meters, ROLLBACK_METRIC, "action", action).increment();
  }

  private BalanceLocker.Held acquire(String tenantId, String batchId) {
    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(
              List.of(BulkBatches.lock(tenantId, batchId)),
              properties.lockWaitTimeout(),
              properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw locked(e);
    }
    if (held == null) {
      throw locked(null);
    }
    return held;
  }

  static ResourceLockedException locked(@Nullable InterruptedException cause) {
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED,
        "failed to acquire the atomic batch lock within the wait timeout",
        null,
        cause);
  }
}
