package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Jledger 15 (Q12, D-115.1, D-115.2): converting a balance to hot and the shard rebalancer. The
 * concurrent tests race conversion and rebalance transfers against postings: they take the same
 * {@link HotBalanceLocks} keys and the same per-transaction floor (ticket 07), so the aggregate
 * always equals the sum of applied postings and no floor is breached.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class HotBalanceMaintenanceIT {

  @Autowired HotBalanceService hot;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired HashChainService chain;
  @Autowired ChainVerificationService verification;

  /** The service test context has no registry; the metrics fall back to the global one. */
  static final SimpleMeterRegistry METERS = new SimpleMeterRegistry();

  String tenant;
  String ledger;

  @BeforeAll
  static void meters() {
    Metrics.globalRegistry.add(METERS);
  }

  @AfterAll
  static void noMeters() {
    Metrics.globalRegistry.remove(METERS);
  }

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("hot-maint", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // ---- conversion ----------------------------------------------------------------------------

  @Test
  void conversionMovesTheAmountsIntoShardsAndKeepsTheAggregate() {
    String id = ordinary();
    credit(id, 1000);
    credit(id, 234);
    debit(id, 300);
    Balance before = get(id);

    Balance after = as(() -> hot.convert(id, 8));

    assertThat(after.shardCount()).isEqualTo(8);
    assertThat(after.balance()).isEqualTo(before.balance()).isEqualTo(BigInteger.valueOf(934));
    assertThat(after.creditBalance()).isEqualTo(before.creditBalance());
    assertThat(after.debitBalance()).isEqualTo(before.debitBalance());
    assertThat(after.version()).isGreaterThan(before.version());
    // The row holds nothing any more; the shards hold it all, spread evenly.
    assertThat(rowBalance(id)).isZero();
    assertThat(shardCount(id)).isEqualTo(BigInteger.valueOf(8));
    assertThat(minShardAvailable(id)).isEqualTo(BigInteger.valueOf(116));
    assertThat(maxShardAvailable(id)).isEqualTo(BigInteger.valueOf(117));

    // Postings keep working on the converted balance, through its shards.
    debit(id, 900);
    assertThat(get(id).balance()).isEqualTo(BigInteger.valueOf(34)).isEqualTo(appliedNet(id));
  }

  @Test
  void anOverdrawnBalanceConvertsWithItsOverdraftOnOneShard() {
    String id = ordinary();
    record(posting(500, id, ordinary(), null, true));
    as(() -> hot.convert(id, 16));
    assertThat(get(id).balance()).isEqualTo(BigInteger.valueOf(-500));
    assertThat(minShardAvailable(id)).isEqualTo(BigInteger.valueOf(-500));
    credit(id, 800);
    assertThat(get(id).balance()).isEqualTo(BigInteger.valueOf(300));
  }

  @Test
  void conversionIsRefusedWithInflightFundsWhenHotOrUnknown() {
    String held = ordinary();
    credit(held, 1000);
    record(TransactionServiceIT.txn("1", held, ordinary()).inflight().build());
    assertCode(() -> hot.convert(held, 8), ErrorCode.BAL_HAS_INFLIGHT);
    assertThat(get(held).shardCount()).isNull();

    String alreadyHot = as(() -> balances.create(newBalance().hot(8))).balanceId();
    assertCode(() -> hot.convert(alreadyHot, 16), ErrorCode.BAL_ALREADY_HOT);

    assertCode(() -> hot.convert("bln_" + UUID.randomUUID(), 8), ErrorCode.BAL_NOT_FOUND);
    assertCode(() -> hot.convert(ordinary(), 12), ErrorCode.BAL_VALIDATION_ERROR);
  }

  // A conversion in the middle of concurrent credits and debits: every posting lands either on the
  // row (before) or on the shards (after), the aggregate equals the sum of applied postings, and
  // the zero floor is never breached, on the row or across the shards.
  @Test
  void conversionRacingPostingsKeepsTheAggregateAndTheFloor() throws Exception {
    String id = ordinary();
    credit(id, 20_000);
    AtomicBoolean converted = new AtomicBoolean();
    CountDownLatch halfway = new CountDownLatch(4 * 20);
    Totals totals;
    try (ExecutorService converter = Executors.newSingleThreadExecutor()) {
      Future<?> conversion =
          converter.submit(() -> {
            halfway.await();
            while (!converted.get()) {
              try {
                as(() -> hot.convert(id, 8));
                converted.set(true);
              } catch (LedgerException e) {
                assertThat(e.code()).isIn(ErrorCode.GEN_RESOURCE_LOCKED, ErrorCode.GEN_CONFLICT);
              }
            }
            return null;
          });
      totals = race(id, 8, 40, 15L, halfway::countDown);
      conversion.get();
    }

    Balance b = get(id);
    assertThat(converted).isTrue();
    assertThat(b.shardCount()).isEqualTo(8);
    assertThat(b.balance())
        .isEqualTo(BigInteger.valueOf(20_000 + totals.credited.get() - totals.debited.get()))
        .isEqualTo(appliedNet(id))
        .isNotNegative();
    assertThat(minShardAvailable(id)).isNotNegative();
    assertThat(rowBalance(id)).isZero();
  }

  // ---- rebalancer ----------------------------------------------------------------------------

  @Test
  void theRebalancerLevelsASkewedHotBalanceWithAZeroSumInternalTransfer() {
    String id = as(() -> balances.create(newBalance().hot(8))).balanceId();
    credit(id, 8_000); // one credit: all on one shard
    assertThat(maxShardAvailable(id)).isEqualTo(BigInteger.valueOf(8_000));
    Balance before = get(id);

    assertThat(as(() -> hot.rebalanceTenant())).isEqualTo(1);

    Balance after = get(id);
    assertThat(after.balance()).isEqualTo(before.balance()).isEqualTo(appliedNet(id));
    assertThat(minShardAvailable(id)).isEqualTo(BigInteger.valueOf(1_000));
    assertThat(maxShardAvailable(id)).isEqualTo(BigInteger.valueOf(1_000));
    // Zero-sum: one transfer from the balance to itself, moving 7000 between shards.
    assertThat(after.creditBalance().subtract(before.creditBalance()))
        .isEqualTo(after.debitBalance().subtract(before.debitBalance()))
        .isEqualTo(BigInteger.valueOf(7_000));
    assertThat(skewGauge(id)).isZero();

    // A level balance is left alone.
    assertThat(as(() -> hot.rebalanceTenant())).isZero();
  }

  @Test
  void rebalanceTransfersAreHiddenFromListingsUnlessAskedForAndAreAudited() {
    String id = as(() -> balances.create(newBalance().hot(8))).balanceId();
    Transaction funding = credit(id, 8_000);
    as(() -> hot.rebalanceTenant());

    List<Transaction> listed = as(() -> queries.list(byBalance(id, List.of()))).data();
    assertThat(listed)
        .extracting(Transaction::transactionId)
        .containsExactly(funding.transactionId());
    assertThat(as(() -> queries.list(byBalance(id, List.of())).data())).hasSize(1);

    FilterCondition explicit =
        FilterCondition.of("reference", FilterOperator.LIKE, "internal.rebalance.%");
    List<Transaction> internal = as(() -> queries.list(byBalance(id, List.of(explicit)))).data();
    assertThat(internal)
        .singleElement()
        .satisfies(t -> {
          assertThat(t.reference()).startsWith(HotBalanceService.REBALANCE_REFERENCE_PREFIX);
          assertThat(t.source()).isEqualTo(id);
          assertThat(t.destination()).isEqualTo(id);
          assertThat(t.preciseAmount()).isEqualTo(BigInteger.valueOf(7_000));
        });
    String rebalanceId = internal.getFirst().transactionId();

    // Audit trail: journal row, and sealed into the tenant's hash chain.
    assertThat(
            count(
                "SELECT count(*)::text FROM ledger.transaction_journal WHERE transaction_id = ?",
                rebalanceId))
        .isOne();
    as(() -> chain.seal(Instant.now().plusSeconds(60), 1000));
    assertThat(
            count(
                "SELECT count(*)::text FROM ledger.transactions WHERE transaction_id = ?"
                    + " AND chain_seq IS NOT NULL",
                rebalanceId))
        .isOne();
    assertThat(verification.verify(tenant)).allSatisfy(r -> assertThat(r.verified()).isTrue());
    // ...and in the ledger_events log (ticket 10).
    assertThat(
            count(
                "SELECT count(*)::text FROM ledger.ledger_events WHERE aggregate_id = ?",
                rebalanceId))
        .isPositive();
  }

  // Rebalance transfers racing debits and credits on one hot balance: the aggregate equals the
  // sum of the applied user postings (rebalances are zero-sum), no shard goes below zero, and the
  // last rebalance leaves the shards level.
  @Test
  void rebalancingRacingPostingsKeepsTheAggregateAndTheFloor() throws Exception {
    String id = as(() -> balances.create(newBalance().hot(8))).balanceId();
    credit(id, 30_000);
    AtomicBoolean stop = new AtomicBoolean();
    AtomicLong rebalances = new AtomicLong();
    Totals totals;
    try (ExecutorService rebalancer = Executors.newSingleThreadExecutor()) {
      Future<?> loop =
          rebalancer.submit(() -> {
            while (!stop.get()) {
              try {
                rebalances.addAndGet(as(() -> hot.rebalanceTenant()));
              } catch (LedgerException e) {
                assertThat(e.code()).isIn(ErrorCode.GEN_RESOURCE_LOCKED, ErrorCode.GEN_CONFLICT);
              }
            }
            return null;
          });
      try {
        totals = race(id, 8, 40, 77L, () -> {});
      } finally {
        stop.set(true);
      }
      loop.get();
    }
    as(() -> hot.rebalanceTenant());

    Balance b = get(id);
    BigInteger expected = BigInteger.valueOf(30_000 + totals.credited.get() - totals.debited.get());
    assertThat(rebalances.get()).isPositive();
    assertThat(b.balance()).isEqualTo(expected).isEqualTo(appliedNet(id)).isNotNegative();
    assertThat(minShardAvailable(id)).isNotNegative();
    // After the last run the skew (max - min) / mean is below the 0.5 threshold: (max - min) * n
    // * 2 < total.
    assertThat(
            maxShardAvailable(id)
                .subtract(minShardAvailable(id))
                .multiply(BigInteger.valueOf(8 * 2)))
        .isLessThan(b.balance());
  }

  // ---- helpers -------------------------------------------------------------------------------

  record Totals(AtomicLong credited, AtomicLong debited) {}

  /** {@code workers} threads post random credits into and debits out of {@code id}. */
  private Totals race(String id, int workers, int perWorker, long seed, Runnable afterEach)
      throws Exception {
    Totals totals = new Totals(new AtomicLong(), new AtomicLong());
    List<String> funders = new ArrayList<>();
    List<String> sinks = new ArrayList<>();
    for (int w = 0; w < workers; w++) {
      funders.add(ordinary());
      sinks.add(ordinary());
    }
    try (ExecutorService pool = Executors.newFixedThreadPool(workers)) {
      List<Future<?>> done = new ArrayList<>();
      for (int w = 0; w < workers; w++) {
        String funder = funders.get(w);
        String sink = sinks.get(w);
        Random random = new Random(seed + w);
        done.add(
            pool.submit(() -> {
              for (int i = 0; i < perWorker; i++) {
                long minor = 100L * (1 + random.nextInt(9));
                boolean credit = random.nextInt(5) < 2;
                NewTransaction t =
                    credit
                        ? posting(minor, funder, id, null, true)
                        : posting(minor, id, sink, null, false);
                try {
                  record(t);
                  (credit ? totals.credited : totals.debited).addAndGet(minor);
                } catch (LedgerException e) {
                  assertThat(e.code())
                      .isIn(
                          ErrorCode.TXN_INSUFFICIENT_FUNDS,
                          ErrorCode.GEN_RESOURCE_LOCKED,
                          ErrorCode.GEN_CONFLICT);
                }
                afterEach.run();
              }
              return null;
            }));
      }
      for (Future<?> f : done) {
        f.get();
      }
    }
    return totals;
  }

  private FilterQuery byBalance(String id, List<FilterCondition> more) {
    List<FilterCondition> filters = new ArrayList<>();
    filters.add(FilterCondition.of("balance_id", FilterOperator.EQ, id));
    filters.addAll(more);
    return new FilterQuery(filters, LogicalOperator.AND, 50, 0, null, SortOrder.DESC, false);
  }

  private void assertCode(Supplier<?> call, ErrorCode code) {
    assertThatThrownBy(() -> as(call))
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private double skewGauge(String id) {
    return METERS.get("ledger.balance.shard.skew").tag("balance_id", id).gauge().value();
  }

  private String ordinary() {
    return as(() -> balances.create(newBalance())).balanceId();
  }

  private Transaction credit(String id, long minor) {
    return record(posting(minor, "@World", id, null, true));
  }

  private Transaction debit(String id, long minor) {
    return record(posting(minor, id, "@Sink", null, false));
  }

  private static NewTransaction posting(
      long minor, String source, String destination, BigDecimal limit, boolean allowOverdraft) {
    return new NewTransaction(
        BigDecimal.valueOf(minor, 2),
        null,
        100,
        "ref_" + UUID.randomUUID(),
        "hot",
        "USD",
        source,
        destination,
        allowOverdraft,
        limit == null ? BigDecimal.ZERO : limit,
        false,
        false,
        true,
        null,
        null,
        null,
        null,
        Map.of());
  }

  private BigInteger appliedNet(String id) {
    return query(
        "SELECT COALESCE(sum(CASE WHEN destination = ? THEN precise_amount ELSE 0 END)"
            + " - sum(CASE WHEN source = ? THEN precise_amount ELSE 0 END), 0)::text"
            + " FROM ledger.transactions WHERE status = 'APPLIED' AND tenant_id = ?"
            + " AND (source = ? OR destination = ?)",
        id,
        id,
        tenant,
        id,
        id);
  }

  private BigInteger minShardAvailable(String id) {
    return query(
        "SELECT min(balance - inflight_debit_balance)::text FROM ledger.balance_shards"
            + " WHERE balance_id = ? AND tenant_id = ?",
        id,
        tenant);
  }

  private BigInteger maxShardAvailable(String id) {
    return query(
        "SELECT max(balance - inflight_debit_balance)::text FROM ledger.balance_shards"
            + " WHERE balance_id = ? AND tenant_id = ?",
        id,
        tenant);
  }

  private BigInteger shardCount(String id) {
    return query(
        "SELECT count(*)::text FROM ledger.balance_shards WHERE balance_id = ? AND tenant_id = ?",
        id,
        tenant);
  }

  private BigInteger rowBalance(String id) {
    return query(
        "SELECT balance::text FROM ledger.balances WHERE balance_id = ? AND tenant_id = ?",
        id,
        tenant);
  }

  private static BigInteger count(String sql, String arg) {
    return query(sql, arg);
  }

  private static BigInteger query(String sql, String... args) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return new BigInteger(rs.getString(1));
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private NewBalance newBalance() {
    return new NewBalance(ledger, "USD", 100L, null, Map.of());
  }

  private Transaction record(NewTransaction t) {
    return as(() -> transactions.record(t));
  }

  private Balance get(String id) {
    return as(() -> balances.get(id, false));
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
