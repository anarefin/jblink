package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.repository.BalanceShardRepository;
import com.jblink.ledger.persistence.repository.BalanceShardRepository.ShardRow;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.HotBalanceMaintenanceRepository;
import com.jblink.ledger.persistence.repository.HotBalanceMaintenanceRepository.ConversionTarget;
import com.jblink.ledger.persistence.repository.HotBalanceMaintenanceRepository.HotBalance;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.HotBalanceRebalanceProperties;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.ShardLeveling;
import com.jblink.ledger.service.domain.TransactionHash;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.ShardSkewMetrics;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.Tenant;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
 * After a conversion commits, {@link HotBalanceLocks#forget} drops the cached "not hot" so this
 * instance's later postings take shard keys. Another instance may keep its cached "not hot" and
 * take the ordinary key: that only serializes its own postings; correctness rests on Postgres.
 */
@Service
public class HotBalanceServiceImpl implements HotBalanceService {

  static final String REBALANCE_DESCRIPTION = "internal shard rebalance";

  private static final Logger log = LoggerFactory.getLogger(HotBalanceServiceImpl.class);
  private static final int TENANT_PAGE = 100;

  private final HotBalanceMaintenanceRepository maintenance;
  private final BalanceShardRepository shards;
  private final BalanceWriteRepository balanceWrites;
  private final TransactionRepository transactions;
  private final BalanceService balances;
  private final TenantService tenants;
  private final HotBalanceLocks lockKeys;
  private final BalanceLocker locker;
  private final TransactionProperties lockProperties;
  private final HotBalanceRebalanceProperties properties;
  private final LedgerEvents ledgerEvents;
  private final ShardSkewMetrics skewMetrics;
  private final IdGenerator ids;
  private final Clock clock;
  private final TransactionTemplate inTransaction;
  private final TransactionTemplate readOnly;

  public HotBalanceServiceImpl(
      HotBalanceMaintenanceRepository maintenance,
      BalanceShardRepository shards,
      BalanceWriteRepository balanceWrites,
      TransactionRepository transactions,
      BalanceService balances,
      TenantService tenants,
      HotBalanceLocks lockKeys,
      BalanceLocker locker,
      TransactionProperties lockProperties,
      HotBalanceRebalanceProperties properties,
      LedgerEvents ledgerEvents,
      ShardSkewMetrics skewMetrics,
      IdGenerator ids,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.maintenance = maintenance;
    this.shards = shards;
    this.balanceWrites = balanceWrites;
    this.transactions = transactions;
    this.balances = balances;
    this.tenants = tenants;
    this.lockKeys = lockKeys;
    this.locker = locker;
    this.lockProperties = lockProperties;
    this.properties = properties;
    this.ledgerEvents = ledgerEvents;
    this.skewMetrics = skewMetrics;
    this.ids = ids;
    this.clock = clock;
    this.inTransaction = new TransactionTemplate(transactionManager);
    this.readOnly = new TransactionTemplate(transactionManager);
    this.readOnly.setReadOnly(true);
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
            inTransaction.executeWithoutResult(s -> convertLocked(balanceId, shardCount));
            return null;
          },
          // Under the lock, so no posting on this instance picks keys from the stale entry.
          () -> lockKeys.forget(tenantId, balanceId));
    } finally {
      lockKeys.forget(tenantId, balanceId);
    }
    return balances.get(balanceId, false);
  }

  private void convertLocked(String balanceId, int shardCount) {
    ConversionTarget target = maintenance.lockForConversion(balanceId);
    if (target == null) {
      throw new NotFoundException(
          ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId));
    }
    if (target.shardCount() != null) {
      throw new ConflictException(
          ErrorCode.BAL_ALREADY_HOT,
          "balance %s is already hot with %d shards".formatted(balanceId, target.shardCount()));
    }
    if (target.inflightCredit().signum() != 0 || target.inflightDebit().signum() != 0) {
      throw new ConflictException(
          ErrorCode.BAL_HAS_INFLIGHT,
          "balance %s has inflight funds; commit or void them before making it hot"
              .formatted(balanceId));
    }
    if (maintenance.convert(balanceId, shardCount) != 1) {
      throw new ConflictException(
          ErrorCode.BAL_ALREADY_HOT, "balance %s is already hot".formatted(balanceId));
    }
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
          log.warn(
              "shard rebalance of tenant {} failed: {}",
              tenant.tenantId(),
              e.getClass().getSimpleName());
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
      List<HotBalance> page = readOnly(() -> maintenance.hotBalances(from, properties.batchSize()));
      for (HotBalance balance : page) {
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
  private boolean rebalance(String tenantId, HotBalance balance) {
    String id = balance.balanceId();
    BigDecimal skew = ShardLeveling.skew(readOnly(() -> maintenance.shardAvailable(id)));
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
            () -> inTransaction.execute(s -> rebalanceLocked(balance, transactionId)),
            () -> {});
    if (after == null) {
      return false;
    }
    skewMetrics.record(tenantId, id, after);
    return true;
  }

  /**
   * Under the balance's lock: locks every shard, plans the leveling and writes it with one zero-sum
   * transfer row. Returns the skew after, or {@code null} when nothing needed moving any more.
   */
  private @Nullable BigDecimal rebalanceLocked(HotBalance balance, String transactionId) {
    String id = balance.balanceId();
    Map<String, @Nullable BigInteger> floors = new HashMap<>();
    floors.put(id, BigInteger.ZERO);
    balanceWrites.declareFloors(floors);
    List<ShardRow> locked = shards.lockAll(id);
    List<BigInteger> available = new ArrayList<>(locked.size());
    for (ShardRow s : locked) {
      available.add(available(s));
    }
    ShardLeveling.Plan plan = ShardLeveling.plan(available);
    if (plan.skew().compareTo(properties.skewThreshold()) < 0 || plan.moved().signum() == 0) {
      return null;
    }
    Map<String, Object> moves = new LinkedHashMap<>();
    List<BigInteger> levelled = new ArrayList<>(available);
    for (ShardRow s : locked) {
      int n = s.shardNo();
      BigInteger credit = plan.credits().getOrDefault(n, BigInteger.ZERO);
      BigInteger debit = plan.debits().getOrDefault(n, BigInteger.ZERO);
      if (credit.signum() == 0 && debit.signum() == 0) {
        continue;
      }
      int rows =
          shards.write(
              id,
              n,
              s.version(),
              s.creditBalance().add(credit),
              s.debitBalance().add(debit),
              s.inflightCreditBalance(),
              s.inflightDebitBalance());
      if (rows == 0) {
        throw new ConflictException(
            ErrorCode.GEN_CONFLICT,
            "Optimistic locking failure: a shard of balance with ID '%s' was updated by another"
                    .formatted(id)
                + " transaction");
      }
      moves.put(String.valueOf(n), credit.subtract(debit).toString());
      levelled.set(n, available.get(n).add(credit).subtract(debit));
    }
    long precision = balance.precision() == null ? 1 : balance.precision();
    BigDecimal amount = Money.amount(plan.moved(), precision);
    String reference = REBALANCE_REFERENCE_PREFIX + transactionId;
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Map<String, Object> metaData = new LinkedHashMap<>();
    metaData.put("internal", "rebalance");
    metaData.put("shard_moves", moves);
    PreparedTransaction row =
        new PreparedTransaction(
            transactionId,
            null,
            reference,
            amount,
            plan.moved(),
            precision,
            balance.currency(),
            REBALANCE_DESCRIPTION,
            id,
            id,
            false,
            BigDecimal.ZERO,
            false,
            false,
            false,
            TransactionStatus.APPLIED,
            TransactionHash.of(amount, reference, balance.currency(), id, id),
            now,
            now,
            null,
            null,
            null,
            metaData);
    transactions.saveAndFlush(TransactionRows.toEntity(row));
    // Audit trail: the row is journalled by trigger and sealed into the hash chain like any
    // posting; transaction.applied goes to ledger_events.
    ledgerEvents.transaction(row);
    return ShardLeveling.skew(levelled);
  }

  private static BigInteger available(ShardRow s) {
    return s.creditBalance().subtract(s.debitBalance()).subtract(s.inflightDebitBalance());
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

  private <T> T readOnly(Supplier<T> work) {
    T result = readOnly.execute(s -> work.get());
    if (result == null) {
      throw new IllegalStateException("read returned nothing");
    }
    return result;
  }

  private static ResourceLockedException locked(@Nullable InterruptedException cause) {
    return new ResourceLockedException(
        ErrorCode.GEN_RESOURCE_LOCKED, TransactionApplier.LOCK_FAILED_MESSAGE, null, cause);
  }
}
