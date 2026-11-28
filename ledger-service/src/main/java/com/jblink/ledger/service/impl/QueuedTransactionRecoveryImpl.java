package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.GoDurations;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.RecoveryRunLog;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.RecoveryProperties;
import com.jblink.ledger.service.domain.FundsCheck;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Stuck-transaction recovery (04 §6), a port of Jblink {@code queue_recovery.go}. Per tenant, up to
 * {@code batch-size} QUEUED parents older than the threshold with no child, oldest first, one at a
 * time (Jblink's single worker, to avoid recovery lock storms). Each stuck parent is:
 *
 * <ol>
 *   <li>rejected (a REJECTED queue copy, 03 §14) when its amount is zero, or when this would be
 *       attempt {@code max-attempts + 1};
 *   <li>rejected when it belongs to a failed atomic batch ({@link AtomicBatchCheck}, ticket 23);
 *   <li>otherwise replayed through the worker's executor ({@link QueuedTransactionProcessor}) with
 *       a fresh queue-copy id: the copy's reference {@code <ref>_q} is unique, so a task still
 *       delivered later is a no-op (CG-2). A reference already used counts as done; an overdraft
 *       limit exceeded is rejected, since a retry cannot change it; any other failure leaves the
 *       parent QUEUED for the next run.
 * </ol>
 *
 * Attempts are tracked in {@code meta_data.recovery_attempts}, {@code recovery_status} and {@code
 * recovery_last_attempt}. A rejection that cannot be written is a failure and leaves the parent in
 * the stuck set. {@code ledger.recovery.total{outcome}} counts each row's outcome.
 */
@Service
public class QueuedTransactionRecoveryImpl implements QueuedTransactionRecovery {

  public static final String METRIC = "ledger.recovery.total";

  static final String RECOVERED = "recovered";
  static final String FAILED = "failed";
  static final String ALREADY_PROCESSED = "already_processed";

  static final String MAX_ATTEMPTS_REASON = "exceeded max queued recovery attempts";
  static final String ATOMIC_BATCH_REASON = "atomic batch failed";

  private static final int TENANT_PAGE = 100;
  private static final Logger log = LoggerFactory.getLogger(QueuedTransactionRecoveryImpl.class);

  /** One row's outcome. */
  enum Result {
    RECOVERED,
    ALREADY_PROCESSED,
    REJECTED,
    FAILED;

    boolean settled() {
      return this != FAILED;
    }

    String tag() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /**
   * Ticket 23's hook: whether a stuck parent belongs to a queued atomic batch that already failed,
   * so it is rejected rather than replayed. None fails until atomic batches exist.
   */
  @FunctionalInterface
  public interface AtomicBatchCheck {
    AtomicBatchCheck NONE = transactionId -> false;

    boolean failed(String transactionId);
  }

  private final QueueRecoveryStore store;
  private final QueuedTransactionProcessor processor;
  private final QueuedTransactionRejecter rejecter;
  private final TenantService tenants;
  private final RecoveryProperties properties;
  private final IdGenerator ids;
  private final Clock clock;
  private final MeterRegistry meters;
  private final @Nullable RecoveryRunLog runLog;
  private final AtomicBatchCheck atomicBatches;

  @Autowired
  public QueuedTransactionRecoveryImpl(
      QueueRecoveryStore store,
      QueuedTransactionProcessor processor,
      QueuedTransactionRejecter rejecter,
      TenantService tenants,
      RecoveryProperties properties,
      IdGenerator ids,
      Clock clock,
      ObjectProvider<MeterRegistry> meters,
      ObjectProvider<RecoveryRunLog> runLog,
      ObjectProvider<AtomicBatchCheck> atomicBatches) {
    this(
        store,
        processor,
        rejecter,
        tenants,
        properties,
        ids,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry),
        runLog.getIfAvailable(),
        atomicBatches.getIfAvailable(() -> AtomicBatchCheck.NONE));
  }

  QueuedTransactionRecoveryImpl(
      QueueRecoveryStore store,
      QueuedTransactionProcessor processor,
      QueuedTransactionRejecter rejecter,
      TenantService tenants,
      RecoveryProperties properties,
      IdGenerator ids,
      Clock clock,
      MeterRegistry meters,
      @Nullable RecoveryRunLog runLog) {
    this(
        store,
        processor,
        rejecter,
        tenants,
        properties,
        ids,
        clock,
        meters,
        runLog,
        AtomicBatchCheck.NONE);
  }

  private QueuedTransactionRecoveryImpl(
      QueueRecoveryStore store,
      QueuedTransactionProcessor processor,
      QueuedTransactionRejecter rejecter,
      TenantService tenants,
      RecoveryProperties properties,
      IdGenerator ids,
      Clock clock,
      MeterRegistry meters,
      @Nullable RecoveryRunLog runLog,
      AtomicBatchCheck atomicBatches) {
    this.store = store;
    this.processor = processor;
    this.rejecter = rejecter;
    this.tenants = tenants;
    this.properties = properties;
    this.ids = ids;
    this.clock = clock;
    this.meters = meters;
    this.runLog = runLog;
    this.atomicBatches = atomicBatches;
  }

  @Override
  public RecoveryRun recoverBoundTenant(Duration threshold) {
    String tenant =
        TenantContext.current()
            .orElseThrow(() ->
                new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
    if (threshold.compareTo(properties.minimumThreshold()) < 0) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR,
          "threshold must be at least " + GoDurations.format(properties.minimumThreshold()));
    }
    Tally tally = new Tally(clock.instant());
    recoverTenant(tenant, threshold, tally);
    return finish(tally.run(RecoveryRun.MANUAL, tenant, threshold, clock.instant()));
  }

  @Override
  public RecoveryRun recoverAllTenants() {
    Duration threshold = properties.stuckThreshold();
    Tally tally = new Tally(clock.instant());
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant tenant : page) {
        try {
          TenantContext.callAs(
              tenant.tenantId(),
              () -> {
                recoverTenant(tenant.tenantId(), threshold, tally);
                return null;
              });
        } catch (RuntimeException e) {
          log.warn(
              "stuck queue recovery of tenant {} failed: {}",
              tenant.tenantId(),
              e.getClass().getSimpleName());
        }
      }
      if (page.size() < TENANT_PAGE) {
        break;
      }
    }
    return finish(tally.run(RecoveryRun.SCHEDULED, null, threshold, clock.instant()));
  }

  private void recoverTenant(String tenant, Duration threshold, Tally tally) {
    List<QueueRecoveryStore.StuckTransaction> stuck =
        store.findStuck(clock.instant().minus(threshold), properties.batchSize());
    if (stuck.isEmpty()) {
      return;
    }
    log.info(
        "processing {} stuck queued transactions of tenant {} (threshold={})",
        stuck.size(),
        tenant,
        GoDurations.format(threshold));
    for (QueueRecoveryStore.StuckTransaction row : stuck) {
      tally.add(processStuck(tenant, row));
    }
  }

  /** One stuck parent of {@code tenant} (bound by the caller for the store). */
  Result processStuck(String tenant, QueueRecoveryStore.StuckTransaction stuck) {
    MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, stuck.transactionId());
    try {
      Result result = settle(tenant, stuck);
      LedgerMetrics.counter(meters, METRIC, "outcome", result.tag()).increment();
      return result;
    } finally {
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }

  private Result settle(String tenant, QueueRecoveryStore.StuckTransaction stuck) {
    int attempts = stuck.attempts() + 1;
    TransactionTask task =
        new TransactionTask(
            tenant, ids.next("txn"), stuck.transactionId(), clock.instant(), 0, null);
    if (stuck.preciseAmount().signum() <= 0) {
      log.warn("stuck transaction {} has a zero amount, rejecting", stuck.transactionId());
      return reject(task, QueuedTransactionProcessorImpl.ZERO_AMOUNT, "validation");
    }
    if (attempts > properties.maxAttempts()) {
      log.warn(
          "stuck transaction {} exceeded max recovery attempts ({}), rejecting",
          stuck.transactionId(),
          properties.maxAttempts());
      return reject(task, MAX_ATTEMPTS_REASON, "max_retries");
    }
    if (atomicBatches.failed(stuck.transactionId())) {
      return reject(task, ATOMIC_BATCH_REASON, "atomic_batch");
    }

    TaskOutcome outcome = processor.process(task);
    if (outcome.kind() == TaskOutcome.Kind.APPLIED) {
      log.info(
          "recovered stuck transaction {} via queue copy {}",
          stuck.transactionId(),
          task.transactionId());
      recordAttempt(stuck.transactionId(), attempts, RECOVERED);
      return Result.RECOVERED;
    }
    if (outcome.kind() == TaskOutcome.Kind.ALREADY_PROCESSED) {
      log.info("stuck transaction {} already processed", stuck.transactionId());
      recordAttempt(stuck.transactionId(), attempts, ALREADY_PROCESSED);
      return Result.ALREADY_PROCESSED;
    }
    RuntimeException failure = outcome.failure();
    if (isOverdraftLimitExceeded(failure)) {
      log.warn(
          "stuck transaction {} exceeds its overdraft limit, rejecting", stuck.transactionId());
      return reject(task, FundsCheck.OVERDRAFT_LIMIT_EXCEEDED, "overdraft_limit");
    }
    log.warn(
        "stuck transaction {} could not be recovered: {}",
        stuck.transactionId(),
        describe(failure));
    recordAttempt(stuck.transactionId(), attempts, FAILED);
    return Result.FAILED;
  }

  /**
   * The executor's sentinel, matched by code and Jblink's fixed message (D-3), never by a substring
   * of an arbitrary error.
   */
  static boolean isOverdraftLimitExceeded(@Nullable RuntimeException failure) {
    return failure instanceof LedgerException le
        && le.code() == ErrorCode.TXN_INSUFFICIENT_FUNDS
        && FundsCheck.OVERDRAFT_LIMIT_EXCEEDED.equals(le.getMessage());
  }

  /**
   * Writes the REJECTED queue copy. A write that fails is returned as {@link Result#FAILED} so the
   * parent stays QUEUED with no child, in the stuck set, for the next run.
   */
  private Result reject(TransactionTask task, String reason, String reasonTag) {
    RejectionOutcome outcome;
    try {
      outcome = rejecter.reject(task, reason, reasonTag);
    } catch (RuntimeException e) {
      log.error(
          "failed to reject stuck transaction {}: {}; leaving it QUEUED so recovery can retry",
          task.parentTransactionId(),
          e.getClass().getSimpleName());
      return Result.FAILED;
    }
    return outcome.kind() == RejectionOutcome.Kind.REJECTED
        ? Result.REJECTED
        : Result.ALREADY_PROCESSED;
  }

  private void recordAttempt(String transactionId, int attempts, String status) {
    try {
      store.recordAttempt(transactionId, attempts, status, clock.instant());
    } catch (RuntimeException e) {
      log.error(
          "failed to update recovery metadata for transaction {}: {}",
          transactionId,
          e.getClass().getSimpleName());
    }
  }

  private RecoveryRun finish(RecoveryRun run) {
    if (runLog != null) {
      try {
        runLog.record(run);
      } catch (RuntimeException e) {
        log.warn("could not record the recovery run: {}", e.getClass().getSimpleName());
      }
    }
    if (run.failed() > 0) {
      log.error(
          "stuck queue recovery recovered {} of {} with {} failures",
          run.recovered(),
          run.examined(),
          run.failed());
    }
    return run;
  }

  private static String describe(@Nullable RuntimeException e) {
    if (e == null) {
      return "unknown";
    }
    return e instanceof LedgerException le ? le.code().name() : e.getClass().getSimpleName();
  }

  /** Counts of one run, across tenants. */
  private static final class Tally {
    private final Instant startedAt;
    private int examined;
    private int recovered;
    private int rejected;
    private int failed;

    Tally(Instant startedAt) {
      this.startedAt = startedAt;
    }

    synchronized void add(Result result) {
      examined++;
      if (result.settled()) {
        recovered++;
      } else {
        failed++;
      }
      if (result == Result.REJECTED) {
        rejected++;
      }
    }

    synchronized RecoveryRun run(
        String trigger, @Nullable String tenant, Duration threshold, Instant finishedAt) {
      return new RecoveryRun(
          trigger, tenant, threshold, startedAt, finishedAt, examined, recovered, rejected, failed);
    }
  }
}
