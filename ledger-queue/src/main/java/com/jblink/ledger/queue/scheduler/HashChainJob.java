package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.metrics.ChainMetrics;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.Tenant;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockingTaskExecutor.TaskResult;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The hash chain sealer (03 §13; Jblink {@code ChainProcessor.processTick}, {@code
 * chain_worker.go:131}): every poll interval, the worker that wins the ShedLock lock {@value
 * #LOCK_NAME} seals each tenant's rows created before {@code now - trailing-delay}, batch by batch
 * (at most {@value com.jblink.ledger.queue.config.HashChainProperties#MAX_BATCHES_PER_TICK} per
 * tenant per tick), then records the tenant's {@code ledger.chain.*} gauges. The per-tenant {@code
 * chain_state} row lock keeps the chain linear even if two nodes ever tick together.
 *
 * <p>At most once per {@code verify-interval} the tick also replays each tenant's chain through
 * {@link ChainVerificationService} (jledger 07, D-107; spec Phase 2 item 6). The result goes to
 * {@link ChainMetrics#VERIFY_STATUS}; a mismatch is logged at ERROR with only the tenant id, the
 * sequence, the row id and the reason (no PII).
 */
public class HashChainJob {

  public static final String LOCK_NAME = "hashchain";

  private static final int TENANT_PAGE = 100;
  private static final Logger log = LoggerFactory.getLogger(HashChainJob.class);

  private final LockingTaskExecutor locks;
  private final TenantService tenants;
  private final HashChainService chain;
  private final ChainMetrics metrics;
  private final int batchSize;
  private final int maxBatches;
  private final Duration trailingDelay;
  private final Duration lockAtMostFor;
  private final ChainVerificationService verification;
  private final Duration verifyInterval;
  private final Clock clock;
  private volatile @Nullable Instant lastVerified;

  public HashChainJob(
      LockingTaskExecutor locks,
      TenantService tenants,
      HashChainService chain,
      ChainMetrics metrics,
      int batchSize,
      int maxBatches,
      Duration trailingDelay,
      Duration lockAtMostFor,
      ChainVerificationService verification,
      Duration verifyInterval,
      Clock clock) {
    this.verification = verification;
    this.verifyInterval = verifyInterval;
    this.locks = locks;
    this.tenants = tenants;
    this.chain = chain;
    this.metrics = metrics;
    this.batchSize = batchSize;
    this.maxBatches = maxBatches;
    this.trailingDelay = trailingDelay;
    this.lockAtMostFor = lockAtMostFor;
    this.clock = clock;
  }

  /** The schedule's entry point; never throws, so the schedule survives failures. */
  @Scheduled(
      fixedDelayString = "${ledger.transaction.hashchain.poll-interval:5s}",
      initialDelayString = "${ledger.transaction.hashchain.poll-interval:5s}")
  public void scheduled() {
    try {
      run();
    } catch (RuntimeException e) {
      log.warn("hash chain sealing failed: {}", e.toString());
    }
  }

  /**
   * One tick if this node wins the lock.
   *
   * @return the rows sealed, or {@code -1} when another node holds the lock
   */
  public int run() {
    TaskResult<Integer> result;
    try {
      result =
          locks.executeWithLock(
              this::sealAllTenants,
              new LockConfiguration(clock.instant(), LOCK_NAME, lockAtMostFor, Duration.ZERO));
    } catch (RuntimeException | Error e) {
      throw e;
    } catch (Throwable e) {
      throw new IllegalStateException(e);
    }
    if (!result.wasExecuted()) {
      return -1;
    }
    Integer sealed = result.getResult();
    return sealed == null ? 0 : sealed;
  }

  private Integer sealAllTenants() {
    Instant now = clock.instant();
    Instant cutoff = now.minus(trailingDelay);
    Instant last = lastVerified;
    boolean verify = last == null || !now.isBefore(last.plus(verifyInterval));
    if (verify) {
      lastVerified = now;
    }
    int sealed = 0;
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant tenant : page) {
        try {
          sealed += TenantContext.callAs(tenant.tenantId(), () -> sealTenant(cutoff));
        } catch (RuntimeException e) {
          log.warn("hash chain sealing of tenant {} failed: {}", tenant.tenantId(), e.toString());
        }
        if (verify) {
          verify(tenant.tenantId());
        }
      }
      if (page.size() < TENANT_PAGE) {
        break;
      }
    }
    if (sealed > 0) {
      log.debug("hash chain sealed {} rows", sealed);
    }
    return sealed;
  }

  private void verify(String tenantId) {
    try {
      for (ChainReport report : verification.verify(tenantId)) {
        metrics.recordVerification(report);
        if (!report.verified()) {
          log.error(
              "hash chain verification failed: tenant={} broken_seq={} transaction_id={}"
                  + " reason={}",
              report.tenantId(),
              report.brokenSeq(),
              report.brokenTransactionId(),
              report.reason());
        }
      }
    } catch (RuntimeException e) {
      log.warn("hash chain verification of tenant {} failed: {}", tenantId, e.toString());
    }
  }

  private int sealTenant(Instant cutoff) {
    int sealed = 0;
    for (int i = 0; i < maxBatches; i++) {
      int n = chain.seal(cutoff, batchSize);
      sealed += n;
      if (n < batchSize) {
        break;
      }
    }
    metrics.record(chain.status(cutoff));
    return sealed;
  }
}
