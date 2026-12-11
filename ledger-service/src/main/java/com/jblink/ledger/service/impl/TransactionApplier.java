package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.service.PreTransactionHooks;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Transaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 03 §4 steps 2 and 10 around {@link TransactionWriter}: acquires the multi-lock on both balances
 * (04 §2, CG-1), runs the write as its own database transaction, and releases the lock after the
 * commit, whatever happens. Not transactional itself, so the lock always outlives the commit. The
 * worker (ticket 14) reuses it with {@link Path#WORKER}.
 */
@Component
public class TransactionApplier {

  static final String LOCK_WAIT_METRIC = "ledger.lock.wait";
  static final String LOCK_FAILED_METRIC = "ledger.lock.failed.total";
  static final String LOCK_FAILED_MESSAGE =
      "failed to acquire the balance locks within the wait timeout; retry the request";

  /** The {@code path} tag of the lock metrics (09 §2). */
  public enum Path {
    SYNC("sync"),
    WORKER("worker");

    private final String tag;

    Path(String tag) {
      this.tag = tag;
    }

    public String tag() {
      return tag;
    }
  }

  private final BalanceLocker locker;
  private final TransactionWriter writer;
  private final TransactionProperties properties;
  private final MeterRegistry meters;
  private final PreTransactionHooks preHooks;
  private final HotBalanceLocks lockKeys;

  public TransactionApplier(
      BalanceLocker locker,
      TransactionWriter writer,
      TransactionProperties properties,
      ObjectProvider<MeterRegistry> meters,
      PreTransactionHooks preHooks,
      HotBalanceLocks lockKeys) {
    this.lockKeys = lockKeys;
    this.preHooks = preHooks;
    this.locker = locker;
    this.writer = writer;
    this.properties = properties;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  /**
   * Writes {@code t} under the locks of both its balances.
   *
   * @throws ResourceLockedException {@code GEN_RESOURCE_LOCKED} when the locks were not all
   *     acquired within {@code ledger.transaction.lock-wait-timeout}; nothing is written then
   */
  public Transaction apply(String tenantId, PreparedTransaction t, Path path) {
    return apply(tenantId, t, path, null);
  }

  /**
   * {@link #apply(String, PreparedTransaction, Path)}, storing {@code requestFingerprint} on the
   * row (03 §3.1; only the row that carries the client's reference has one).
   */
  public Transaction apply(
      String tenantId, PreparedTransaction t, Path path, byte @Nullable [] requestFingerprint) {
    // Ticket 27 (03 §4 step 3, D-12): pre-transaction hooks are queued, never awaited.
    preHooks.beforeExecution(
        tenantId, TransactionRows.toModel(TransactionRows.toEntity(t), t.skipQueue()));
    // Jledger 14 (D-114): a hot balance is locked per shard, ordinary ones per balance.
    List<String> keys =
        lockKeys.keys(tenantId, t.transactionId(), List.of(t.source(), t.destination()));
    long started = System.nanoTime();
    BalanceLocker.Held held;
    try {
      held = locker.tryAcquire(keys, properties.lockWaitTimeout(), properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw locked(path, e);
    } finally {
      LedgerMetrics.timer(meters, LOCK_WAIT_METRIC, "path", path.tag())
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
    }
    if (held == null) {
      throw locked(path, null);
    }
    try (held) {
      return writer.write(t, requestFingerprint, path);
    }
  }

  private ResourceLockedException locked(Path path, @Nullable InterruptedException cause) {
    LedgerMetrics.counter(meters, LOCK_FAILED_METRIC, "path", path.tag()).increment();
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, LOCK_FAILED_MESSAGE, null, cause);
  }
}
