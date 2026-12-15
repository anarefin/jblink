package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.service.BalanceHistoryService;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.MutableClock;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Daily balance snapshots (03 §12, 02 §2.9) against PostgreSQL: all six fields with the last
 * APPLIED row, at most one per balance per UTC day, the append-only trigger and RLS (10 §4, §6).
 * Ports Jblink {@code database/balance_snapshot_test.go} ({@code TakeBalanceSnapshots}).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import({LedgerContainersConfiguration.class, BalanceSnapshotServiceIT.Clocks.class})
class BalanceSnapshotServiceIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }
  }

  @Autowired BalanceSnapshotService snapshots;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MutableClock clock;
  @Autowired BalanceHistoryService history;
  @Autowired TransactionTemplate tx;

  String ledger;

  @BeforeEach
  void setUp() {
    clock.set(Instant.parse("2026-11-20T10:00:00Z"));
    ledger = ledgers.create(new NewLedger("snapshots", Map.of())).ledgerId();
  }

  // TestTakeBalanceSnapshots: six fields, the last APPLIED row, snapshot_time = now.
  @Test
  void aSnapshotHoldsTheSixFieldsAndTheLastAppliedRow() {
    String b = balance();
    transfer("@World", b, "100", false);
    Transaction last = transfer(b, "@Fees", "30", false);
    // INFLIGHT rows move inflight sums but are not APPLIED, so they are not last_tx.
    transfer(b, "@Fees", "5", true);

    assertThat(snapshots.takeSnapshots(1000)).isGreaterThanOrEqualTo(1);

    assertThat(
            snapshotRows(
                "SELECT balance || ',' || credit_balance || ',' || debit_balance || ',' ||"
                    + " inflight_balance || ',' || inflight_credit_balance || ',' ||"
                    + " inflight_debit_balance || ',' || currency || ',' || last_tx_id || ',' ||"
                    + " (last_tx_seq = (SELECT id FROM ledger.transactions WHERE transaction_id"
                    + " = last_tx_id)) || ',' || (snapshot_time = '2026-11-20T10:00:00Z')"
                    + " FROM ledger.balance_snapshots WHERE balance_id = ?",
                b))
        .containsExactly("7000,10000,3000,-500,0,500,USD," + last.transactionId() + ",true,true");
  }

  @Test
  void aBalanceWithNoAppliedRowGetsANullSequence() {
    String b = balance();
    snapshots.takeSnapshots(1000);

    assertThat(
            snapshotRows(
                "SELECT coalesce(last_tx_id, 'null') || ',' || coalesce(last_tx_seq::text, 'null')"
                    + " FROM ledger.balance_snapshots WHERE balance_id = ?",
                b))
        .containsExactly("null,null");
  }

  // 02 §2.9 uq_snapshot_balance_day: a second run on the same UTC day neither duplicates nor fails.
  @Test
  void atMostOneSnapshotPerBalancePerUtcDayAcrossBatches() {
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      ids.add(balance());
    }
    // A run covers every balance of the shared database: counts are at least this test's.
    assertThat(snapshots.takeSnapshots(2)).isGreaterThanOrEqualTo(5);

    clock.set(Instant.parse("2026-11-20T23:59:59Z"));
    String late = balance();
    assertThat(snapshots.takeSnapshots(2)).isGreaterThanOrEqualTo(1);
    assertThat(snapshots.takeSnapshots(2)).isZero();

    clock.set(Instant.parse("2026-11-21T00:00:00Z"));
    assertThat(snapshots.takeSnapshots(2)).isGreaterThanOrEqualTo(6);

    ids.add(late);
    for (String id : ids) {
      assertThat(
              snapshotRows(
                  "SELECT (snapshot_time AT TIME ZONE 'UTC')::date FROM ledger.balance_snapshots"
                      + " WHERE balance_id = ? ORDER BY snapshot_time",
                  id))
          .containsExactly(
              LocalDate.of(2026, 11, 20).toString(), LocalDate.of(2026, 11, 21).toString());
    }
  }

  @Test
  void startSnapshotsRunsInTheBackground() {
    String b = balance();
    snapshots.startSnapshots(1000);

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(
                    snapshotRows(
                        "SELECT balance_id FROM ledger.balance_snapshots WHERE balance_id = ?", b))
                .containsExactly(b));
  }

  // Jledger 17 (D-117.1): a snapshot is append-only; not even meta_data changes, nor can it go.
  @Test
  void aSnapshotIsAppendOnly() throws SQLException {
    String b = balance();
    snapshots.takeSnapshots(1000);

    for (String sql :
        List.of(
            "UPDATE ledger.balance_snapshots SET meta_data = '{\"k\":\"v\"}' WHERE balance_id = ?",
            "UPDATE ledger.balance_snapshots SET credit_balance = 1 WHERE balance_id = ?",
            "DELETE FROM ledger.balance_snapshots WHERE balance_id = ?")) {
      assertThatThrownBy(() -> superuser(sql, b))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("append-only");
    }
    assertThat(
            snapshotRows(
                "SELECT credit_balance || ',' || meta_data FROM ledger.balance_snapshots"
                    + " WHERE balance_id = ?",
                b))
        .containsExactly("0,{}");
  }

  /**
   * 03 §12 watermark check (final review 26–40): a snapshot taken while a write to the balance is
   * still uncommitted must not lose that write on replay. Every writer updates the balance row
   * (taking its row lock) before it inserts the APPLIED row, so that row's {@code id} is drawn
   * after every committed row of the balance and lands above the snapshot's {@code last_tx_seq}; a
   * concurrent writer of the same balance waits on the row lock (and then fails its version check).
   */
  @Test
  void aWriteUncommittedWhileTheSnapshotIsTakenIsReplayedAfterIt() throws Exception {
    String b = balance();
    Transaction first = transfer("@World", b, "100", false);
    CountDownLatch written = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    try {
      CompletableFuture<Transaction> late =
          CompletableFuture.supplyAsync(
              () ->
                  tx.execute(s -> {
                    Transaction t = transfer("@World", b, "50", false);
                    written.countDown();
                    hold(release);
                    return t;
                  }),
              pool);
      assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();

      // The uncommitted row already has its id; the snapshot cannot see it.
      snapshots.takeSnapshots(1000);
      assertThat(
              snapshotRows(
                  "SELECT credit_balance || ',' || last_tx_id FROM ledger.balance_snapshots"
                      + " WHERE balance_id = ?",
                  b))
          .containsExactly("10000," + first.transactionId());

      // Another write of the same balance cannot commit ahead of it.
      CompletableFuture<Object> rival =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return transfer("@World", b, "25", false);
                } catch (RuntimeException e) {
                  return e;
                }
              },
              pool);
      Thread.sleep(500);
      assertThat(rival).isNotDone();

      release.countDown();
      Transaction committed = late.get(10, TimeUnit.SECONDS);
      rival.get(10, TimeUnit.SECONDS);

      assertThat(
              snapshotRows(
                  "SELECT ((SELECT id FROM ledger.transactions WHERE transaction_id = ?)"
                      + " > last_tx_seq)::text FROM ledger.balance_snapshots WHERE balance_id = ?",
                  committed.transactionId(),
                  b))
          .containsExactly("true");
      clock.set(clock.instant().plusSeconds(60));
      var live = balances.get(b, false);
      var replayed = history.balanceAt(b, clock.instant(), false);
      var fromSource = history.balanceAt(b, clock.instant(), true);
      assertThat(replayed.creditBalance()).isEqualTo(live.creditBalance());
      assertThat(replayed.debitBalance()).isEqualTo(live.debitBalance());
      assertThat(replayed.creditBalance()).isEqualTo(fromSource.creditBalance());
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  private static void hold(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("not released");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private Transaction transfer(String source, String destination, String amount, boolean held) {
    return transactions.record(
        new NewTransaction(
            new BigDecimal(amount),
            null,
            100,
            "ref_" + UUID.randomUUID(),
            "snapshots",
            "USD",
            source,
            destination,
            true,
            BigDecimal.ZERO,
            held,
            false,
            true,
            null,
            null,
            null,
            null,
            Map.of()));
  }

  private String balance() {
    return balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
  }

  private static void superuser(String sql, String arg) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      ps.executeUpdate();
    }
  }

  private static List<String> snapshotRows(String sql, String... args) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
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
