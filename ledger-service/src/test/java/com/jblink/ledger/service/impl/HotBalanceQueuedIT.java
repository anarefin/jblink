package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Jledger 14 (D-114): the worker paths on a hot balance. A queued batch that touches a hot balance
 * is never coalesced (each transaction is applied alone, with its own floor, under the shard lock
 * scheme), and queued debits processed by workers while sync debits hit the same hot balance never
 * overdraw it.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
class HotBalanceQueuedIT extends CoalescingSupport {

  @Autowired MeterRegistry meters;

  @BeforeEach
  void setUp() {
    tenant(Map.of());
  }

  @Test
  void aQueuedBatchOnAHotBalanceIsAppliedOneTransactionAtATime() {
    String hot = hotFunded("100");
    String dst = balance();
    Transaction leader = queue(txn("5", hot, dst));
    Transaction sibling = queue(txn("3", hot, dst));
    double batches = batches("success");

    TaskOutcome outcome = process(leader);

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(copyStatus(sibling)).isNull();
    assertThat(batches("success")).isEqualTo(batches);
    assertThat(process(sibling).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(balanceOf(hot)).isEqualTo(BigInteger.valueOf(10000 - 800));
  }

  // Workers settle queued debits while sync debits race them on the same hot balance; together
  // they ask for more than it holds. Whatever interleaving happens, the hot balance never goes
  // below zero, no shard does, and it equals its funding minus what was applied.
  @Test
  void queuedAndSyncDebitsOnOneHotBalanceNeverOverdrawIt() throws Exception {
    String hot = hotFunded("100");
    List<Transaction> queued = new ArrayList<>();
    for (int i = 0; i < 15; i++) {
      queued.add(queue(txn("4", hot, balance())));
    }
    List<String> syncSinks = new ArrayList<>();
    for (int i = 0; i < 15; i++) {
      syncSinks.add(balance());
    }

    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
      List<Future<?>> done = new ArrayList<>();
      for (Transaction parent : queued) {
        done.add(
            pool.submit(() -> {
              start.await();
              return settle(parent);
            }));
      }
      for (String sink : syncSinks) {
        done.add(
            pool.submit(() -> {
              start.await();
              try {
                return queue(txn("4", hot, sink).sync());
              } catch (LedgerException e) {
                assertThat(e.code())
                    .isIn(
                        ErrorCode.TXN_INSUFFICIENT_FUNDS,
                        ErrorCode.GEN_RESOURCE_LOCKED,
                        ErrorCode.GEN_CONFLICT);
                return null;
              }
            }));
      }
      start.countDown();
      for (Future<?> f : done) {
        f.get();
      }
    }

    BigInteger balance = balanceOf(hot);
    assertThat(balance).isNotNegative();
    assertThat(balance).isEqualTo(appliedNet(hot));
    assertThat(minShardAvailable(hot)).isNotNegative();
    // 30 debits of 400 against 10000: some were refused, and the money that left is accounted.
    assertThat(balance).isLessThan(BigInteger.valueOf(10000));
  }

  private String hotFunded(String amount) {
    String id =
        as(() -> balances.create(new NewBalance(ledger, "USD", null, 100L, null, Map.of()).hot(8)))
            .balanceId();
    as(() -> transactions.record(txn(amount, "@World", id).sync().allowOverdraft().build()));
    return id;
  }

  private double batches(String result) {
    return meters
        .find(QueuedBatchApplier.BATCH_TOTAL_METRIC)
        .tag("result", result)
        .counters()
        .stream()
        .mapToDouble(c -> c.count())
        .sum();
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
}
