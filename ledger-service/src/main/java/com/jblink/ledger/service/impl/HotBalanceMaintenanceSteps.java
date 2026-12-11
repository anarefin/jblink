package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.repository.BalanceShardRepository;
import com.jblink.ledger.persistence.repository.BalanceShardRepository.ShardRow;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.HotBalanceMaintenanceRepository;
import com.jblink.ledger.persistence.repository.HotBalanceMaintenanceRepository.ConversionTarget;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.service.domain.ShardLeveling;
import com.jblink.ledger.service.domain.TransactionHash;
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
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database steps of {@link HotBalanceServiceImpl} (jledger 15, D-115.1, D-115.2), each in its
 * own transaction, which binds {@code app.tenant_id} (07 §2). Split out of the service so the calls
 * go through the Spring proxy: the service takes the Redis locks first and calls these while
 * holding them, so each transaction commits before the locks are released.
 */
@Component
class HotBalanceMaintenanceSteps {

  /** What a rebalance transfer needs of a hot balance. */
  record Target(String balanceId, String currency, @Nullable Long precision) {}

  private final HotBalanceMaintenanceRepository maintenance;
  private final BalanceShardRepository shards;
  private final BalanceWriteRepository balanceWrites;
  private final TransactionRepository transactions;
  private final LedgerEvents ledgerEvents;
  private final Clock clock;

  HotBalanceMaintenanceSteps(
      HotBalanceMaintenanceRepository maintenance,
      BalanceShardRepository shards,
      BalanceWriteRepository balanceWrites,
      TransactionRepository transactions,
      LedgerEvents ledgerEvents,
      Clock clock) {
    this.maintenance = maintenance;
    this.shards = shards;
    this.balanceWrites = balanceWrites;
    this.transactions = transactions;
    this.ledgerEvents = ledgerEvents;
    this.clock = clock;
  }

  /** A page of the tenant's hot balances after {@code after}, in balance id order. */
  @Transactional(readOnly = true)
  public List<Target> hotBalances(String after, int limit) {
    return maintenance.hotBalances(after, limit).stream()
        .map(b -> new Target(b.balanceId(), b.currency(), b.precision()))
        .toList();
  }

  /** The available amount of each shard of a hot balance, in shard order. */
  @Transactional(readOnly = true)
  public List<BigInteger> shardAvailable(String balanceId) {
    return maintenance.shardAvailable(balanceId);
  }

  /**
   * Under the balance's lock: locks the balance row, checks it can be converted and converts it.
   */
  @Transactional
  public void convert(String balanceId, int shardCount) {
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

  /**
   * Under the balance's lock: locks every shard, plans the leveling and writes it with one zero-sum
   * transfer row. Returns the skew after, or {@code null} when nothing needed moving any more.
   */
  @Transactional
  public @Nullable BigDecimal rebalance(
      Target balance, String transactionId, BigDecimal skewThreshold) {
    String id = balance.balanceId();
    Map<String, @Nullable BigInteger> floors = new HashMap<>();
    floors.put(id, BigInteger.ZERO);
    balanceWrites.declareFloors(floors);
    List<ShardRow> locked = shards.lockAll(id);
    List<BigInteger> available = new ArrayList<>(locked.size());
    for (ShardRow s : locked) {
      available.add(
          s.creditBalance().subtract(s.debitBalance()).subtract(s.inflightDebitBalance()));
    }
    ShardLeveling.Plan plan = ShardLeveling.plan(available);
    if (plan.skew().compareTo(skewThreshold) < 0 || plan.moved().signum() == 0) {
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
    String reference = HotBalanceService.REBALANCE_REFERENCE_PREFIX + transactionId;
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
            HotBalanceServiceImpl.REBALANCE_DESCRIPTION,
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
}
