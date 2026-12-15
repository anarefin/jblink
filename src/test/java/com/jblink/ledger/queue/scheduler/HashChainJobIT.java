package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.queue.QueueTestApplication;
import com.jblink.ledger.queue.support.OwnDatabase;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.metrics.ChainMetrics;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * The hash chain sealer (03 §13, 09 §1.1, §2) on the worker profile: {@code @Scheduled} every poll
 * interval and ShedLock-guarded. Ports Jblink {@code TestChainProcessor_ChainsAcrossTicks}, and
 * checks that queue copies applied by the partition worker are sealed in apply order. The class has
 * a database of its own: the chain is ledger-wide.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true",
      "ledger.outbox.poll-interval=200ms",
      "ledger.snapshots.enabled=false",
      "ledger.transaction.hashchain.enabled=true",
      "ledger.transaction.hashchain.poll-interval=200ms",
      "ledger.transaction.hashchain.trailing-delay=0s",
      "ledger.transaction.hashchain.batch-size=3",
      "ledger.transaction.hashchain.verify-interval=0s"
    })
@Import(HashChainJobIT.Meters.class)
@DirtiesContext
class HashChainJobIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }

    @Bean
    static DynamicPropertyRegistrar ownDatabase() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  static final String DATABASE = "hash_chain_job_it";

  /** The rows of this test: those touching a balance of its ledger (parameter: the ledger id). */
  static final String OWN_ROWS =
      "(source IN (SELECT balance_id FROM ledger.balances WHERE ledger_id = ?)"
          + " OR destination IN (SELECT balance_id FROM ledger.balances WHERE ledger_id = ?))";

  @Autowired HashChainJob job;
  @Autowired HashChainService chain;
  @Autowired LockProvider lockProvider;
  @Autowired ChainMetrics metrics;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MeterRegistry meters;
  @Autowired Clock clock;
  @Autowired com.jblink.ledger.service.ChainVerificationService verification;

  String ledger;

  @BeforeEach
  void freshLedger() {
    ledger = as(() -> ledgers.create(new NewLedger("chain", Map.of()))).ledgerId();
  }

  // TestChainProcessor_ChainsAcrossTicks, with the worker applying queue copies in between.
  @Test
  void queuedRowsAppliedByTheWorkerAreSealedInApplyOrder() {
    String source = balance();
    String destination = balance();
    for (int i = 0; i < 7; i++) {
      queue(source, destination, String.valueOf(i + 1));
    }

    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> count("status = 'APPLIED' AND reference LIKE '%\\_q'") == 7);
    await().atMost(Duration.ofSeconds(30)).until(() -> count("chain_seq IS NULL") == 0);

    // Rows of earlier tests come first in the chain: this test's 14 follow, in id order.
    List<String> byId =
        rows("SELECT chain_seq::text FROM ledger.transactions WHERE " + OWN_ROWS + " ORDER BY id");
    assertThat(byId).hasSize(14);
    long first = Long.parseLong(byId.getFirst());
    for (int i = 0; i < byId.size(); i++) {
      assertThat(byId.get(i)).isEqualTo(String.valueOf(first + i));
    }
    ChainReport report = as(() -> chain.verify());
    assertThat(report.verified()).isTrue();
    assertThat(report.lastSeq()).isEqualTo(first + 13);

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          assertThat(gauge(ChainMetrics.HEAD_SEQ)).isEqualTo(first + 13);
          assertThat(gauge(ChainMetrics.BACKLOG)).isZero();
          assertThat(gauge(ChainMetrics.LAG_SECONDS)).isZero();
        });
  }

  // Of several nodes ticking together at most one seals at a time, and the chain stays linear.
  @Test
  void nodesTickingTogetherNeverForkTheChain() throws Exception {
    String source = balance();
    for (int i = 0; i < 20; i++) {
      record(source, "@Fees", "1");
    }
    List<HashChainJob> nodes = new ArrayList<>();
    nodes.add(job);
    for (int i = 0; i < 3; i++) {
      nodes.add(
          new HashChainJob(
              new DefaultLockingTaskExecutor(lockProvider),
              chain,
              metrics,
              3,
              50,
              Duration.ZERO,
              Duration.ofMinutes(1),
              verification,
              Duration.ofHours(1),
              clock));
    }
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> runs = new ArrayList<>();
      for (int round = 0; round < 5; round++) {
        for (HashChainJob node : nodes) {
          runs.add(pool.submit(node::run));
        }
      }
      for (Future<Integer> run : runs) {
        run.get();
      }
    }

    await().atMost(Duration.ofSeconds(30)).until(() -> count("chain_seq IS NULL") == 0);
    assertThat(
            rows(
                "SELECT count(DISTINCT chain_seq)::text FROM ledger.transactions WHERE "
                    + OWN_ROWS))
        .containsExactly("20");
    assertThat(as(() -> chain.verify()).verified()).isTrue();
  }

  // Jledger 07 (D-107): every tick also verifies the chain; a tampered row flips the verify-status
  // gauge to 0 (mismatch), and it reads 1 (OK) while the chain matches. The row is put back after.
  @Test
  void aTamperedChainRowFlipsTheVerifyStatusMetric() throws SQLException {
    String source = balance();
    for (int i = 0; i < 3; i++) {
      record(source, "@Fees", "1");
    }
    await().atMost(Duration.ofSeconds(30)).until(() -> count("chain_seq IS NULL") == 0);
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertThat(gauge(ChainMetrics.VERIFY_STATUS)).isEqualTo(1));

    String second =
        rows("SELECT transaction_id || ',' || chain_hash FROM ledger.transactions WHERE "
                + OWN_ROWS
                + " ORDER BY chain_seq")
            .get(1);
    String id = second.substring(0, second.indexOf(','));
    String hash = second.substring(second.indexOf(',') + 1);

    setChainHash(id, "f".repeat(64));
    try {
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertThat(gauge(ChainMetrics.VERIFY_STATUS)).isZero());
    } finally {
      setChainHash(id, hash);
    }
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertThat(gauge(ChainMetrics.VERIFY_STATUS)).isEqualTo(1));
  }

  private static void setChainHash(String transactionId, String hash) throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.transactions SET chain_hash = ? WHERE transaction_id = ?")) {
      ps.setString(1, hash);
      ps.setString(2, transactionId);
      assertThat(ps.executeUpdate()).isEqualTo(1);
    }
  }

  private double gauge(String name) {
    return meters.get(name).gauge().value();
  }

  private void queue(String source, String destination, String amount) {
    transfer(source, destination, amount, false);
  }

  private void record(String source, String destination, String amount) {
    transfer(source, destination, amount, true);
  }

  private void transfer(String source, String destination, String amount, boolean skipQueue) {
    as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal(amount),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "chain",
                "USD",
                source,
                destination,
                true,
                BigDecimal.ZERO,
                false,
                false,
                skipQueue,
                null,
                null,
                null,
                null,
                Map.of())));
  }

  private String balance() {
    return as(() -> balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return work.get();
  }

  private long count(String where) {
    return Long.parseLong(
        rows("SELECT count(*)::text FROM ledger.transactions WHERE " + OWN_ROWS + " AND " + where)
            .getFirst());
  }

  private List<String> rows(String sql) {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, ledger);
      ps.setString(2, ledger);
      try (ResultSet rs = ps.executeQuery()) {
        List<String> rows = new ArrayList<>();
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
        return rows;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
