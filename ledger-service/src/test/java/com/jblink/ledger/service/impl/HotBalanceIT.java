package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceHistoryService;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Jledger 14 (Q12, D-114): hot balances through the transaction engine. Concurrent random credits
 * and debits land on shards, callers only ever see the aggregate, the aggregate equals the sum of
 * the postings, and neither the zero floor nor an overdraft limit is breached across shards.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class HotBalanceIT {

  static final int WORKERS = 8;
  static final int POSTINGS_PER_WORKER = 40;

  @Autowired TransactionService transactions;
  @Autowired InflightService inflight;
  @Autowired BalanceService balances;
  @Autowired BalanceSnapshotService snapshots;
  @Autowired BalanceHistoryService history;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("hot", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void aHotBalanceShowsItsShardCountAndStartsEmpty() {
    Balance hot = as(() -> balances.create(newBalance().hot(16)));
    assertThat(hot.shardCount()).isEqualTo(16);
    assertThat(get(hot.balanceId()).balance()).isZero();
    assertThat(as(() -> balances.create(newBalance())).shardCount()).isNull();
  }

  // Property: under concurrent random credits and debits (debits larger than any single shard is
  // likely to hold), the aggregate equals the sum of the postings that succeeded, and it never
  // goes below zero: refused debits are refused as insufficient funds, not breached.
  @Test
  void theAggregateEqualsTheSumOfPostingsUnderConcurrentCreditsAndDebits() throws Exception {
    String hot = as(() -> balances.create(newBalance().hot(8))).balanceId();
    Totals totals = race(hot, null, 11L);

    Balance b = get(hot);
    assertThat(totals.credited.get()).isPositive();
    assertThat(totals.debited.get()).isPositive();
    assertThat(b.creditBalance()).isEqualTo(BigInteger.valueOf(totals.credited.get()));
    assertThat(b.debitBalance()).isEqualTo(BigInteger.valueOf(totals.debited.get()));
    assertThat(b.balance())
        .isEqualTo(BigInteger.valueOf(totals.credited.get() - totals.debited.get()))
        .isNotNegative();
    assertThat(b.balance()).isEqualTo(appliedNet(hot));
    assertThat(minShardAvailable(hot)).isNotNegative();
  }

  @Test
  void anOverdraftLimitIsNeverBreachedAcrossShards() throws Exception {
    String hot = as(() -> balances.create(newBalance().hot(8))).balanceId();
    // 5.00 major units = 500 minor.
    Totals totals = race(hot, new BigDecimal("5"), 23L);

    Balance b = get(hot);
    assertThat(b.balance())
        .isEqualTo(BigInteger.valueOf(totals.credited.get() - totals.debited.get()))
        .isGreaterThanOrEqualTo(BigInteger.valueOf(-500));
    assertThat(b.balance()).isEqualTo(appliedNet(hot));
    assertThat(totals.refused.get()).isPositive();
  }

  // A hold on a hot balance, then a partial commit and a void of the rest: the aggregate moves as
  // for an ordinary balance, whichever shards the hold landed on.
  @Test
  void holdsOnAHotBalanceCommitAndVoidOnTheAggregate() {
    String hot = as(() -> balances.create(newBalance().hot(8))).balanceId();
    String sink = as(() -> balances.create(newBalance())).balanceId();
    for (int i = 0; i < 4; i++) {
      record(TransactionServiceIT.txn("10", "@World", hot).allowOverdraft().build());
    }
    Transaction hold = record(TransactionServiceIT.txn("35", hot, sink).inflight().build());
    Balance held = get(hot);
    assertThat(held.inflightDebitBalance()).isEqualTo(BigInteger.valueOf(3500));
    assertThat(held.balance()).isEqualTo(BigInteger.valueOf(4000));

    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(),
                InflightAction.COMMIT,
                new BigDecimal("20"),
                null,
                null,
                true)));
    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(), InflightAction.VOID, null, null, null, true)));

    Balance after = get(hot);
    assertThat(after.inflightDebitBalance()).isZero();
    assertThat(after.debitBalance()).isEqualTo(BigInteger.valueOf(2000));
    assertThat(after.balance()).isEqualTo(BigInteger.valueOf(2000));
    assertThat(get(sink).creditBalance()).isEqualTo(BigInteger.valueOf(2000));
  }

  // Every read path: get, list, snapshot and balance-at-time show the aggregate.
  @Test
  void everyReadPathShowsTheAggregate() {
    String hot = as(() -> balances.create(newBalance().hot(8))).balanceId();
    for (int i = 0; i < 6; i++) {
      record(TransactionServiceIT.txn("7", "@World", hot).allowOverdraft().build());
    }
    BigInteger expected = BigInteger.valueOf(4200);
    assertThat(get(hot).balance()).isEqualTo(expected);
    List<Balance> listed =
        as(() ->
                balances.list(
                    new FilterQuery(
                        List.of(FilterCondition.of("balance_id", FilterOperator.EQ, hot)),
                        LogicalOperator.AND,
                        10,
                        0,
                        null,
                        SortOrder.DESC,
                        false)))
            .data();
    assertThat(listed).singleElement().satisfies(l -> assertThat(l.balance()).isEqualTo(expected));

    as(() -> snapshots.takeSnapshots(1000));
    assertThat(snapshotBalance(hot)).isEqualTo(expected);
    assertThat(
            as(() -> history.balanceAt(hot, Instant.now().plusSeconds(1), false)).creditBalance())
        .isEqualTo(expected);
  }

  record Totals(AtomicLong credited, AtomicLong debited, AtomicLong refused) {}

  /**
   * {@link #WORKERS} threads, each with its own funding and sink balance, post random credits into
   * and debits out of {@code hot}.
   */
  private Totals race(String hot, BigDecimal overdraftLimit, long seed) throws Exception {
    Totals totals = new Totals(new AtomicLong(), new AtomicLong(), new AtomicLong());
    List<String> funders = new ArrayList<>();
    List<String> sinks = new ArrayList<>();
    for (int w = 0; w < WORKERS; w++) {
      funders.add(as(() -> balances.create(newBalance())).balanceId());
      sinks.add(as(() -> balances.create(newBalance())).balanceId());
    }
    try (ExecutorService pool = Executors.newFixedThreadPool(WORKERS)) {
      List<Future<?>> done = new ArrayList<>();
      for (int w = 0; w < WORKERS; w++) {
        String funder = funders.get(w);
        String sink = sinks.get(w);
        Random random = new Random(seed + w);
        done.add(
            pool.submit(() -> {
              for (int i = 0; i < POSTINGS_PER_WORKER; i++) {
                long minor = 100L * (1 + random.nextInt(9));
                boolean credit = random.nextInt(5) < 2;
                NewTransaction t =
                    credit
                        ? posting(minor, funder, hot, null, true)
                        : posting(minor, hot, sink, overdraftLimit, overdraftLimit != null);
                try {
                  record(t);
                  (credit ? totals.credited : totals.debited).addAndGet(minor);
                } catch (LedgerException e) {
                  assertThat(e.code())
                      .isIn(
                          ErrorCode.TXN_INSUFFICIENT_FUNDS,
                          ErrorCode.GEN_RESOURCE_LOCKED,
                          ErrorCode.GEN_CONFLICT);
                  totals.refused.incrementAndGet();
                }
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
        "SELECT COALESCE(sum(CASE WHEN destination = ? THEN precise_amount ELSE -precise_amount"
            + " END), 0)::text FROM ledger.transactions WHERE status = 'APPLIED' AND tenant_id = ?"
            + " AND (source = ? OR destination = ?)",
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

  private BigInteger snapshotBalance(String id) {
    return query(
        "SELECT balance::text FROM ledger.balance_snapshots WHERE balance_id = ? AND tenant_id = ?"
            + " ORDER BY snapshot_time DESC LIMIT 1",
        id,
        tenant);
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
    return new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of());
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
