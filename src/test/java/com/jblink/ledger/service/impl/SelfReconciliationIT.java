package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ReversalService;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.LedgerEvent;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.SelfReconReport;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.IsolatedDatabase;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Jledger 12 (Q16, Phase 2 item 7, D-112.1): the self-reconciliation recomputes every balance of
 * the ledger from its transactions. A clean ledger records {@code ledger.self_recon.completed} with
 * counts; a balance tampered with behind the triggers (as the owner, by direct SQL) records {@code
 * ledger.self_recon.drift} naming it and its amounts, and raises the drift counter.
 *
 * <p>Each test runs against a database of its own, since the run covers every balance.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import({IsolatedDatabase.class, SelfReconciliationIT.Meters.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class SelfReconciliationIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @Autowired SelfReconciliationService selfRecon;
  @Autowired LedgerEventService feed;
  @Autowired TransactionService transactions;
  @Autowired InflightService inflight;
  @Autowired ReversalService reversals;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MeterRegistry meters;

  String ledger;
  String world;
  String alice;
  String bob;
  String hot;

  @BeforeEach
  void ledgerWithActivity() {
    ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
    world = balance(null);
    alice = balance(null);
    bob = balance(null);
    hot = balance(8);
    transactions.record(TransactionServiceIT.txn("100", world, alice).allowOverdraft().build());
    transactions.record(TransactionServiceIT.txn("30", alice, bob).build());
    transactions.record(TransactionServiceIT.txn("40", alice, hot).build());
    transactions.record(TransactionServiceIT.txn("15", hot, bob).build());
    Transaction hold =
        transactions.record(TransactionServiceIT.txn("20", alice, bob).inflight().build());
    inflight.act(
        new InflightActionRequest(
            hold.transactionId(),
            InflightAction.COMMIT,
            null,
            BigInteger.valueOf(500),
            null,
            true));
    inflight.act(
        new InflightActionRequest(
            hold.transactionId(), InflightAction.VOID, null, null, null, true));
    transactions.record(TransactionServiceIT.txn("7", bob, alice).inflight().build());
    Transaction payout = transactions.record(TransactionServiceIT.txn("10", alice, world).build());
    reversals.reverse(payout.transactionId());
  }

  @Test
  void aCleanLedgerRecordsACompletedEventWithCounts() {
    SelfReconReport report = selfRecon.run(null);

    assertThat(report.trigger()).isEqualTo(SelfReconReport.MANUAL);
    assertThat(report.balancesChecked()).isEqualTo(4);
    assertThat(report.drifts()).isEmpty();
    assertThat(report.clean()).isTrue();

    List<LedgerEvent> completed = events(LedgerEventNames.SELF_RECON_COMPLETED);
    assertThat(completed).hasSize(1);
    Map<String, Object> payload = completed.getFirst().payload();
    assertThat(payload)
        .containsEntry("run_id", report.runId())
        .containsEntry("trigger", "manual")
        .containsEntry("balances_checked", 4)
        .containsEntry("drifting_balances", 0);
    assertThat(events(LedgerEventNames.SELF_RECON_DRIFT)).isEmpty();
    assertThat(driftCount()).isZero();
  }

  @Test
  void aDriftedBalanceRecordsADriftEventAndRaisesTheMetric() throws SQLException {
    tamper(
        "UPDATE ledger.balances SET credit_balance = credit_balance + 700,"
            + " balance = balance + 700 WHERE balance_id = ?",
        alice);
    tamper(
        "UPDATE ledger.balance_shards SET debit_balance = debit_balance + 3,"
            + " balance = balance - 3 WHERE balance_id = ? AND shard_no = 0",
        hot);

    SelfReconReport report = selfRecon.run(null);

    assertThat(report.clean()).isFalse();
    assertThat(report.drifts())
        .extracting(SelfReconReport.BalanceDrift::balanceId)
        .containsExactlyInAnyOrder(alice, hot);
    SelfReconReport.BalanceDrift aliceDrift =
        report.drifts().stream().filter(d -> d.balanceId().equals(alice)).findFirst().orElseThrow();
    // alice: +100 -30 -40 -5 (commit) +10 (reversal) -10 (payout) = 25.00 USD = 2500 minor units.
    assertThat(aliceDrift.fields())
        .containsEntry("balance", new SelfReconReport.Amounts(bi(3200), bi(2500)))
        .containsEntry("credit_balance", new SelfReconReport.Amounts(bi(11700), bi(11000)))
        .doesNotContainKey("debit_balance");
    SelfReconReport.BalanceDrift hotDrift =
        report.drifts().stream().filter(d -> d.balanceId().equals(hot)).findFirst().orElseThrow();
    assertThat(hotDrift.fields())
        .containsEntry("debit_balance", new SelfReconReport.Amounts(bi(1503), bi(1500)))
        .containsEntry("balance", new SelfReconReport.Amounts(bi(2497), bi(2500)));

    List<LedgerEvent> drift = events(LedgerEventNames.SELF_RECON_DRIFT);
    assertThat(drift).hasSize(1);
    Map<String, Object> payload = drift.getFirst().payload();
    assertThat(payload)
        .containsEntry("run_id", report.runId())
        .containsEntry("balances_checked", 4)
        .containsEntry("drifting_balances", 2);
    assertThat(payload.get("drifts").toString())
        .contains(alice)
        .contains(hot)
        .contains("credit_balance")
        .contains("11700")
        .contains("11000");
    assertThat(events(LedgerEventNames.SELF_RECON_COMPLETED)).isEmpty();
    assertThat(driftCount()).isEqualTo(2);
  }

  @Test
  void aScheduledFireIsRecordedOnceEvenIfRunTwice() {
    Instant fire = Instant.parse("2026-12-10T18:30:00Z");

    SelfReconReport first = selfRecon.run(fire);
    selfRecon.run(fire);

    assertThat(first.trigger()).isEqualTo(SelfReconReport.SCHEDULED);
    assertThat(first.scheduledFor()).isEqualTo(fire);
    List<LedgerEvent> completed = events(LedgerEventNames.SELF_RECON_COMPLETED);
    assertThat(completed).hasSize(1);
    assertThat(completed.getFirst().payload())
        .containsEntry("trigger", "scheduled")
        .containsEntry("scheduled_for", fire.toString());
  }

  // Jledger 18 (D-118.2): the drift counter and both run outcomes exist from start-up, at zero
  // before any run, so the SelfReconDrift alert sees the first drift as an increase.
  @Test
  void theDriftAndRunSeriesExistBeforeAnyRun() {
    assertThat(registered(meters.find(SelfReconciliationServiceImpl.DRIFT_METRIC).counters()))
        .isTrue();
    for (String outcome : List.of("clean", "drift")) {
      assertThat(
              registered(
                  meters
                      .find(SelfReconciliationServiceImpl.RUNS_METRIC)
                      .tag("outcome", outcome)
                      .counters()))
          .isTrue();
    }
  }

  /** One of {@code counters} was registered at start-up, before any run. */
  private static boolean registered(java.util.Collection<Counter> counters) {
    return !counters.isEmpty();
  }

  private double driftCount() {
    Counter c = meters.find(SelfReconciliationServiceImpl.DRIFT_METRIC).counter();
    return c == null ? 0 : c.count();
  }

  private List<LedgerEvent> events(String type) {
    return feed.feed(0, LedgerEventService.MAX_LIMIT, type).events();
  }

  private static BigInteger bi(long v) {
    return BigInteger.valueOf(v);
  }

  /** Writes behind the triggers (replica role), as corruption or a bug in a raw path would. */
  private void tamper(String sql, String balanceId) throws SQLException {
    try (Connection c = IsolatedDatabase.superuserConnection()) {
      try (Statement s = c.createStatement()) {
        s.execute("SET session_replication_role = replica");
      }
      try (PreparedStatement ps = c.prepareStatement(sql)) {
        ps.setString(1, balanceId);
        assertThat(ps.executeUpdate()).isEqualTo(1);
      }
    }
  }

  private String balance(@Nullable Integer shardCount) {
    return balances
        .create(new NewBalance(ledger, "USD", 100L, null, Map.of(), shardCount))
        .balanceId();
  }
}
