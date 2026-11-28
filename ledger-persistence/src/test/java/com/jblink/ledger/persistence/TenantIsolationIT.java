package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.LedgerEntity;
import com.jblink.ledger.persistence.repository.LedgerRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 07 §2, 02 §3, 10 §4: as {@code ledger_app}, tenant A cannot read, count, update or insert tenant
 * B's rows through any repository method, and a transaction without {@code app.tenant_id} sees
 * nothing (fail closed). Seed rows are written as the container superuser, which bypasses RLS.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class TenantIsolationIT {

  @Autowired LedgerRepository ledgers;
  @Autowired TransactionTemplate tx;
  @Autowired JdbcTemplate jdbc;

  String tenantA;
  String tenantB;
  String ledgerA;
  String ledgerB;
  long ledgerBRowId;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    ledgerA = "ldg_" + UUID.randomUUID();
    ledgerB = "ldg_" + UUID.randomUUID();
    asSuperuser(
        "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    asSuperuser(
        "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'a'), (?, ?, 'b')",
        tenantA,
        ledgerA,
        tenantB,
        ledgerB);
    ledgerBRowId =
        Long.parseLong(
            superuserQuery("SELECT id FROM ledger.ledgers WHERE ledger_id = ?", ledgerB)
                .getFirst());
  }

  @Test
  void tenantACannotReadOrCountTenantBRows() {
    inTenant(
        tenantA,
        () -> {
          List<String> visible = ledgers.findAll().stream().map(LedgerEntity::getLedgerId).toList();
          assertThat(visible).contains(ledgerA).doesNotContain(ledgerB);
          assertThat(ledgers.findAll()).allMatch(l -> l.getTenantId().equals(tenantA));
          assertThat(ledgers.count()).isEqualTo(1);
          assertThat(ledgers.findById(ledgerBRowId)).isEmpty();
          assertThat(ledgers.existsById(ledgerBRowId)).isFalse();
          assertThat(ledgers.findByLedgerId(ledgerB)).isEmpty();
          assertThat(ledgers.findByLedgerId(ledgerA)).isPresent();
          assertThat(ledgers.countByTenantId(tenantB)).isZero();
          return null;
        });
  }

  @Test
  void tenantACannotUpdateOrDeleteTenantBRows() {
    inTenant(
        tenantA,
        () -> {
          assertThat(ledgers.rename(ledgerB, "hijacked")).isZero();
          ledgers.deleteById(ledgerBRowId);
          ledgers.deleteAll();
          return null;
        });

    assertThat(superuserQuery("SELECT name FROM ledger.ledgers WHERE ledger_id = ?", ledgerB))
        .containsExactly("b");
    assertThat(superuserQuery("SELECT name FROM ledger.ledgers WHERE ledger_id = ?", ledgerA))
        .isEmpty();
  }

  @Test
  void savedRowsAlwaysBelongToTheBoundTenant() {
    String created = "ldg_" + UUID.randomUUID();
    LedgerEntity saved = inTenant(tenantA, () -> ledgers.save(new LedgerEntity(created, "new")));

    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    assertThat(superuserQuery("SELECT tenant_id FROM ledger.ledgers WHERE ledger_id = ?", created))
        .containsExactly(tenantA);
    assertThat(inTenant(tenantB, () -> ledgers.findByLedgerId(created))).isEmpty();
  }

  @Test
  void tenantACannotInsertARowOwnedByTenantB() {
    assertThatThrownBy(() ->
            inTenant(
                tenantA,
                () ->
                    jdbc.update(
                        "INSERT INTO ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'x')",
                        tenantB,
                        "ldg_" + UUID.randomUUID())))
        .rootCause()
        .hasMessageContaining("row-level security");
  }

  @Test
  void aTransactionWithoutATenantSeesNoRows() {
    Long count = tx.execute(s -> ledgers.count());
    assertThat(count).isZero();
    List<LedgerEntity> all = tx.execute(s -> ledgers.findAll());
    assertThat(all).isEmpty();
    Optional<LedgerEntity> one = tx.execute(s -> ledgers.findByLedgerId(ledgerA));
    assertThat(one).isEmpty();
  }

  @Test
  void aTransactionWithoutATenantCannotInsert() {
    assertThatThrownBy(() ->
            tx.execute(
                s -> ledgers.saveAndFlush(new LedgerEntity("ldg_" + UUID.randomUUID(), "orphan"))))
        .isNotNull();
  }

  @Test
  void theRawRuntimeRoleSeesNothingWithoutTheSetting() throws SQLException {
    try (Connection c = appConnection();
        ResultSet rs = c.createStatement().executeQuery("SELECT count(*) FROM ledger.ledgers")) {
      rs.next();
      assertThat(rs.getLong(1)).isZero();
    }
  }

  @Test
  void theRuntimeRoleCannotReadTheTenantsTable() throws SQLException {
    try (Connection c = appConnection()) {
      assertThatThrownBy(() -> c.createStatement().executeQuery("SELECT * FROM ledger.tenants"))
          .hasMessageContaining("permission denied");
    }
  }

  @Test
  void ledgersCarryTheRlsTemplate() {
    List<String> flags =
        superuserQuery(
            "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                + " WHERE oid = 'ledger.ledgers'::regclass");
    assertThat(flags).containsExactly("true,true");
    assertThat(
            superuserQuery(
                "SELECT qual || ' | ' || with_check FROM pg_policies"
                    + " WHERE schemaname = 'ledger' AND tablename = 'ledgers'"
                    + " AND policyname = 'tenant_isolation'"))
        .singleElement()
        .asString()
        .contains("current_setting('app.tenant_id'::text, true)");
    assertThat(
            superuserQuery(
                "SELECT column_default FROM information_schema.columns WHERE table_schema = 'ledger'"
                    + " AND table_name = 'ledgers' AND column_name = 'tenant_id'"))
        .singleElement()
        .asString()
        .contains("current_setting('app.tenant_id'::text, true)");
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static Connection appConnection() throws SQLException {
    return DriverManager.getConnection(
        LedgerContainers.jdbcUrl(), LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD);
  }

  private static void asSuperuser(String sql, String... args) throws SQLException {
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
        List<String> rows = new java.util.ArrayList<>();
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
