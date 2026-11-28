package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceMonitorRow;
import com.jblink.ledger.persistence.repository.BalanceMonitorRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 10 §6 / 07 §2: {@code balance_monitors} carries the RLS template, so as {@code ledger_app} tenant
 * A never reads, changes, transitions or deletes tenant B's monitors. Also pins the 08 §3
 * compare-and-swap at the SQL level and the Jblink {@code database/balance_monitor_state_test.go}
 * re-arm rules.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class BalanceMonitorIsolationIT {

  @Autowired BalanceMonitorRepository monitors;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String balanceA;
  String balanceB;
  String monitorB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    String ledgerA = "ldg_" + UUID.randomUUID();
    String ledgerB = "ldg_" + UUID.randomUUID();
    balanceA = "bln_" + UUID.randomUUID();
    balanceB = "bln_" + UUID.randomUUID();
    monitorB = "mon_" + UUID.randomUUID();
    superuser(
        "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    superuser(
        "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'a'), (?, ?, 'b')",
        tenantA,
        ledgerA,
        tenantB,
        ledgerB);
    superuser(
        "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency)"
            + " VALUES (?, ?, ?, 'USD'), (?, ?, ?, 'USD')",
        tenantA,
        balanceA,
        ledgerA,
        tenantB,
        balanceB,
        ledgerB);
    superuser(
        "INSERT INTO ledger.balance_monitors (tenant_id, monitor_id, balance_id, field, operator,"
            + " value, precision, precise_value) VALUES (?, ?, ?, 'balance', '>', 10, 100, 1000)",
        tenantB,
        monitorB,
        balanceB);
  }

  @Test
  void tenantACannotSeeOrChangeTenantBsMonitors() {
    inTenant(
        tenantA,
        () -> {
          assertThat(monitors.findByMonitorId(monitorB)).isEmpty();
          assertThat(monitors.findByBalanceId(balanceB)).isEmpty();
          assertThat(monitors.findAll())
              .extracting(BalanceMonitorRow::monitorId)
              .doesNotContain(monitorB);
          assertThat(
                  monitors.update(
                      monitorB,
                      balanceB,
                      "balance",
                      "<",
                      BigDecimal.ONE,
                      1,
                      BigInteger.ONE,
                      "hijacked",
                      "level"))
              .isZero();
          assertThat(monitors.transition(monitorB, balanceB, true, 99)).isEmpty();
          assertThat(monitors.delete(monitorB)).isZero();
          return null;
        });

    assertThat(
            superuserQuery(
                "SELECT operator || ',' || condition_state || ',' || state_version"
                    + " FROM ledger.balance_monitors WHERE monitor_id = ?",
                monitorB))
        .containsExactly(">,false,0");
  }

  @Test
  void aMonitorIsCreatedInTheBoundTenantOnly() {
    BalanceMonitorRow created = create(tenantA, balanceA);

    assertThat(created.trigger()).isEqualTo("edge");
    assertThat(created.conditionState()).isFalse();
    assertThat(
            superuserQuery(
                "SELECT tenant_id FROM ledger.balance_monitors WHERE monitor_id = ?",
                created.monitorId()))
        .containsExactly(tenantA);
    assertThat(inTenant(tenantB, () -> monitors.findByMonitorId(created.monitorId()))).isEmpty();
  }

  // RLS hides the other tenant's balance, but a foreign key would not: the service checks first.
  @Test
  void withoutATenantNothingIsVisible() {
    Optional<BalanceMonitorRow> found = tx.execute(s -> monitors.findByMonitorId(monitorB));
    assertThat(found).isEmpty();
    assertThatThrownBy(() -> create(null, balanceA)).isNotNull();
  }

  // 08 §3: a later version moves the state once, an earlier or equal one never does.
  @Test
  void theCasRecordsAVersionOnlyOnceAndNeverGoesBack() {
    String id = create(tenantA, balanceA).monitorId();

    assertThat(inTenant(tenantA, () -> monitors.transition(id, balanceA, true, 5))).contains(false);
    assertThat(inTenant(tenantA, () -> monitors.transition(id, balanceA, true, 5))).isEmpty();
    assertThat(inTenant(tenantA, () -> monitors.transition(id, balanceA, false, 4))).isEmpty();
    assertThat(inTenant(tenantA, () -> monitors.transition(id, balanceA, false, 6))).contains(true);
    // A balance the monitor does not watch never moves it.
    assertThat(inTenant(tenantA, () -> monitors.transition(id, "bln_other", true, 100))).isEmpty();
    BalanceMonitorRow row = inTenant(tenantA, () -> monitors.findByMonitorId(id)).orElseThrow();
    assertThat(row.conditionState()).isFalse();
    assertThat(row.stateVersion()).isEqualTo(6);
  }

  // Jblink TestUpdateMonitor_RearmsOnlyWhenWatchChanges.
  @Test
  void anUpdateReArmsTheEdgeStateOnlyWhenWhatItWatchesChanges() {
    BalanceMonitorRow m = create(tenantA, balanceA);
    inTenant(tenantA, () -> monitors.transition(m.monitorId(), balanceA, true, 3));

    update(m, m.field(), m.preciseValue(), "renamed");
    BalanceMonitorRow renamed =
        inTenant(tenantA, () -> monitors.findByMonitorId(m.monitorId())).orElseThrow();
    assertThat(renamed.conditionState()).isTrue();
    assertThat(renamed.stateVersion()).isEqualTo(3);
    assertThat(renamed.description()).isEqualTo("renamed");

    update(m, m.field(), BigInteger.valueOf(5000), "renamed");
    BalanceMonitorRow moved =
        inTenant(tenantA, () -> monitors.findByMonitorId(m.monitorId())).orElseThrow();
    assertThat(moved.conditionState()).isFalse();
    assertThat(moved.stateVersion()).isZero();
    assertThat(moved.callBackUrl()).isEqualTo("https://hooks.example/cb");
  }

  @Test
  void theTableCarriesTheRlsTemplate() {
    assertThat(
            superuserQuery(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.balance_monitors'::regclass"))
        .containsExactly("true,true");
    assertThat(
            superuserQuery(
                "SELECT count(*) FROM pg_policies WHERE schemaname = 'ledger'"
                    + " AND tablename = 'balance_monitors' AND policyname = 'tenant_isolation'"))
        .containsExactly("1");
  }

  private BalanceMonitorRow create(String tenant, String balance) {
    Supplier<BalanceMonitorRow> work =
        () ->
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
                "edge");
    return tenant == null ? tx.execute(s -> work.get()) : inTenant(tenant, work);
  }

  private void update(BalanceMonitorRow m, String field, BigInteger precise, String description) {
    inTenant(
        tenantA,
        () ->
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

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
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

  private static List<String> superuserQuery(String sql, String... args) {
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
