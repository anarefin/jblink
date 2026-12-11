package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.HotBalanceRebalanceProperties;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.ShardLeveling;
import com.jblink.ledger.service.impl.HotBalanceMaintenanceSteps.Target;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.HotBalanceRebalanceMetrics;
import com.jblink.ledger.service.metrics.ShardSkewMetrics;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.Tenant;
import java.math.BigDecimal;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Converting a balance to hot and the shard rebalancer (jledger 15, Q12, D-115.1, D-115.2).
 *
 * <p>Both take the locks every other writer of the balance takes, so neither races a posting:
 *
 * <ul>
 *   <li><b>Redis</b>: the {@link HotBalanceLocks} keys of the balance for this operation's id,
 *       through the same {@link BalanceLocker} and timeouts as {@link TransactionApplier}. For a
 *       conversion that is the ordinary balance key every posting to the (not yet hot) balance
 *       takes; for a rebalance it is a shard key, like any posting to a hot balance.
 *   <li><b>Postgres</b> (the final guard): a conversion locks the balance row ({@code FOR UPDATE})
 *       and bumps its version, so a posting that loaded the row before is refused by its version
 *       check; a rebalance locks every shard in shard order (the slow path's lock) and writes each
 *       with a version check. Each declares its own floor first, as every writer does (ticket 07):
 *       a rebalance declares the strict floor 0, and its plan never takes a shard below its target,
 *       so it can never pass it.
 * </ul>
 *
 * The database work runs in {@link HotBalanceMaintenanceSteps}, one transaction per step, called
 * while the Redis locks are held, so each commits before they are released.
 *
 * <p>After a conversion commits, {@link HotBalanceLocks#forget} drops the cached "not hot" so this
 * instance's later postings take shard keys. Another instance may keep its cached "not hot" and
 * take the ordinary key: that only serializes its own postings; correctness rests on Postgres.
 */
@Service
public class HotBalanceServiceImpl implements HotBalanceService {

  static final String REBALANCE_DESCRIPTION = "internal shard rebalance";

  private static final Logger log = LoggerFactory.getLogger(HotBalanceServiceImpl.class);
  private static final int TENANT_PAGE = 100;

  private final HotBalanceMaintenanceSteps steps;
  private final BalanceService balances;
  private final TenantService tenants;
  private final HotBalanceLocks lockKeys;
  private final BalanceLocker locker;
  private final TransactionProperties lockProperties;
  private final HotBalanceRebalanceProperties properties;
  private final ShardSkewMetrics skewMetrics;
  private final HotBalanceRebalanceMetrics rebalanceMetrics;
  private final IdGenerator ids;

  public HotBalanceServiceImpl(
      HotBalanceMaintenanceSteps steps,
      BalanceService balances,
      TenantService tenants,
      HotBalanceLocks lockKeys,
      BalanceLocker locker,
      TransactionProperties lockProperties,
      HotBalanceRebalanceProperties properties,
      ShardSkewMetrics skewMetrics,
      HotBalanceRebalanceMetrics rebalanceMetrics,
      IdGenerator ids) {
    this.steps = steps;
    this.balances = balances;
    this.tenants = tenants;
    this.lockKeys = lockKeys;
    this.locker = locker;
    this.lockProperties = lockProperties;
    this.properties = properties;
    this.skewMetrics = skewMetrics;
    this.rebalanceMetrics = rebalanceMetrics;
    this.ids = ids;
  }

  // ---- conversion (D-115.1) --------------------------------------------------------------------

  @Override
  public Balance convert(String balanceId, int shardCount) {
    if (!NewBalance.SHARD_COUNTS.contains(shardCount)) {
      throw new ValidationException(
          ErrorCode.BAL_VALIDATION_ERROR, "shard_count must be one of 8, 16, 32, 64");
    }
    String tenantId = TenantContext.require();
    String operationId = ids.next("cnv");
    try {
      underLocks(
          tenantId,
          operationId,
          balanceId,
          () -> {
            steps.convert(balanceId, shardCount);
            return null;
          },
          // Under the lock, so no posting on this instance picks keys from the stale entry.
          () -> lockKeys.forget(tenantId, balanceId));
    } finally {
      lockKeys.forget(tenantId, balanceId);
    }
    return balances.get(balanceId, false);
  }

  // ---- rebalancer (D-115.2) --------------------------------------------------------------------

  @Override
  public int rebalanceAllTenants() {
    int written = 0;
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant tenant : page) {
        try {
          written += TenantContext.callAs(tenant.tenantId(), this::rebalanceTenant);
        } catch (RuntimeException e) {
          rebalanceMetrics.failed(tenant.tenantId());
          log.error("shard rebalance of tenant {} failed", tenant.tenantId(), e);
        }
      }
      if (page.size() < TENANT_PAGE) {
        return written;
      }
    }
  }

  @Override
  public int rebalanceTenant() {
    String tenantId = TenantContext.require();
    int written = 0;
    String after = "";
    while (true) {
      String from = after;
      List<Target> page = steps.hotBalances(from, properties.batchSize());
      for (Target balance : page) {
        if (rebalance(tenantId, balance)) {
          written++;
        }
      }
      if (page.size() < properties.batchSize()) {
        return written;
      }
      after = page.getLast().balanceId();
    }
  }

  /** Levels one hot balance if its skew is at least the threshold; whether a transfer was made. */
  private boolean rebalance(String tenantId, Target balance) {
    String id = balance.balanceId();
    BigDecimal skew = ShardLeveling.skew(steps.shardAvailable(id));
    skewMetrics.record(tenantId, id, skew);
    if (skew.compareTo(properties.skewThreshold()) < 0 || balance.precision() == null) {
      return false;
    }
    String transactionId = ids.next("txn");
    BigDecimal after =
        underLocks(
            tenantId,
            transactionId,
            id,
            () -> steps.rebalance(balance, transactionId, properties.skewThreshold()),
            () -> {});
    if (after == null) {
      return false;
    }
    skewMetrics.record(tenantId, id, after);
    return true;
  }

  // ---- shared ----------------------------------------------------------------------------------

  /**
   * Runs {@code work} holding the {@link HotBalanceLocks} keys of {@code balanceId} for {@code
   * operationId}, then {@code beforeRelease} while still holding them.
   */
  private <T extends @Nullable Object> T underLocks(
      String tenantId,
      String operationId,
      String balanceId,
      Supplier<T> work,
      Runnable beforeRelease) {
    List<String> keys = lockKeys.keys(tenantId, operationId, List.of(balanceId));
    BalanceLocker.Held held;
    try {
      held =
          locker.tryAcquire(keys, lockProperties.lockWaitTimeout(), lockProperties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw locked(e);
    }
    if (held == null) {
      throw locked(null);
    }
    try (held) {
      T result = work.get();
      beforeRelease.run();
      return result;
    }
  }

  private static ResourceLockedException locked(@Nullable InterruptedException cause) {
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, TransactionApplier.LOCK_FAILED_MESSAGE, null, cause);
  }
}
