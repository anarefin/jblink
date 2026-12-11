package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.persistence.entity.BalanceMonitorRow;
import com.jblink.ledger.persistence.repository.BalanceMonitorRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code balance_monitors} as {@code ledger_app}: the 08 §3 compare-and-swap at the SQL level and
 * the Jblink {@code database/balance_monitor_state_test.go} re-arm rules.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class BalanceMonitorRepositoryIT {

  @Autowired BalanceMonitorRepository monitors;
  @Autowired TransactionTemplate tx;

  String balanceA;

  @BeforeEach
  void seed() throws SQLException {
    String ledgerA = "ldg_" + UUID.randomUUID();
    balanceA = "bln_" + UUID.randomUUID();
    superuser("INSERT INTO ledger.ledgers (ledger_id, name) VALUES (?, 'a')", ledgerA);
    superuser(
        "INSERT INTO ledger.balances (balance_id, ledger_id, currency) VALUES (?, ?, 'USD')",
        balanceA,
        ledgerA);
  }

  @Test
  void aMonitorIsCreatedArmed() {
    BalanceMonitorRow created = create(balanceA);

    assertThat(created.trigger()).isEqualTo("edge");
    assertThat(created.conditionState()).isFalse();
    assertThat(inTx(() -> monitors.findByMonitorId(created.monitorId()))).isPresent();
    assertThat(inTx(() -> monitors.findByBalanceId(balanceA)))
        .extracting(BalanceMonitorRow::monitorId)
        .containsExactly(created.monitorId());
  }

  // 08 §3: a later version moves the state once, an earlier or equal one never does.
  @Test
  void theCasRecordsAVersionOnlyOnceAndNeverGoesBack() {
    String id = create(balanceA).monitorId();

    assertThat(inTx(() -> monitors.transition(id, balanceA, true, 5))).contains(false);
    assertThat(inTx(() -> monitors.transition(id, balanceA, true, 5))).isEmpty();
    assertThat(inTx(() -> monitors.transition(id, balanceA, false, 4))).isEmpty();
    assertThat(inTx(() -> monitors.transition(id, balanceA, false, 6))).contains(true);
    // A balance the monitor does not watch never moves it.
    assertThat(inTx(() -> monitors.transition(id, "bln_other", true, 100))).isEmpty();
    BalanceMonitorRow row = inTx(() -> monitors.findByMonitorId(id)).orElseThrow();
    assertThat(row.conditionState()).isFalse();
    assertThat(row.stateVersion()).isEqualTo(6);
  }

  // Jblink TestUpdateMonitor_RearmsOnlyWhenWatchChanges.
  @Test
  void anUpdateReArmsTheEdgeStateOnlyWhenWhatItWatchesChanges() {
    BalanceMonitorRow m = create(balanceA);
    inTx(() -> monitors.transition(m.monitorId(), balanceA, true, 3));

    update(m, m.field(), m.preciseValue(), "renamed");
    BalanceMonitorRow renamed = inTx(() -> monitors.findByMonitorId(m.monitorId())).orElseThrow();
    assertThat(renamed.conditionState()).isTrue();
    assertThat(renamed.stateVersion()).isEqualTo(3);
    assertThat(renamed.description()).isEqualTo("renamed");

    update(m, m.field(), BigInteger.valueOf(5000), "renamed");
    BalanceMonitorRow moved = inTx(() -> monitors.findByMonitorId(m.monitorId())).orElseThrow();
    assertThat(moved.conditionState()).isFalse();
    assertThat(moved.stateVersion()).isZero();
    assertThat(moved.callBackUrl()).isEqualTo("https://hooks.example/cb");
  }

  private BalanceMonitorRow create(String balance) {
    return inTx(() ->
        monitors.insert(
            "mon_" + UUID.randomUUID(),
            balance,
            "balance",
            ">",
            new BigDecimal("10.00"),
            100,
            BigInteger.valueOf(1000),
            null,
            "https://hooks.example/cb",
            "edge"));
  }

  private void update(BalanceMonitorRow m, String field, BigInteger precise, String description) {
    inTx(() ->
        monitors.update(
            m.monitorId(),
            m.balanceId(),
            field,
            m.operator(),
            m.value(),
            m.precision(),
            precise,
            description,
            m.trigger()));
  }

  private <T> T inTx(Supplier<T> work) {
    return tx.execute(s -> work.get());
  }

  private static void superuser(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }
}
