package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 07 schema (02 §2.4; BAL-1..3, AM-1, D-10, D-15; 10 §6): the database itself refuses any
 * balance row that breaks the balance equations, scopes indicator uniqueness to the tenant, keeps
 * currency and a fixed precision immutable, and isolates balances by RLS.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class BalanceSchemaIT {

  @Autowired BalanceRepository balances;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String ledgerA;
  String ledgerB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    ledgerA = "ldg_" + UUID.randomUUID();
    ledgerB = "ldg_" + UUID.randomUUID();
    sql("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    sql(
        "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'a'), (?, ?, 'b'),"
            + " (?, ?, 'General Ledger'), (?, ?, 'General Ledger')",
        tenantA,
        ledgerA,
        tenantB,
        ledgerB,
        tenantA,
        "general_ledger_id:" + tenantA,
        tenantB,
        "general_ledger_id:" + tenantB);
  }

  @Test
  void aNewBalanceStartsEmptyAtVersionOneAndKeepsExactAmounts() {
    BalanceEntity saved = inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA)));

    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    assertThat(saved.getVersion()).isEqualTo(1);
    assertThat(saved.getCreatedAt()).isNotNull();
    assertThat(saved.getBalance()).isZero();
    assertThat(saved.getCreditBalance()).isZero();
    assertThat(saved.getInflightDebitBalance()).isZero();

    BigInteger huge = new BigInteger("1" + "0".repeat(70));
    sqlUnchecked(
        "UPDATE ledger.balances SET credit_balance = ?::numeric, balance = ?::numeric"
            + " WHERE balance_id = ?",
        huge.toString(),
        huge.toString(),
        saved.getBalanceId());
    BalanceEntity reread =
        inTenant(tenantA, () -> balances.findByBalanceId(saved.getBalanceId()).orElseThrow());
    assertThat(reread.getCreditBalance()).isEqualTo(huge);
    assertThat(reread.getBalance()).isEqualTo(huge);
  }

  // BAL-1, BAL-2, BAL-3: each CHECK fires on its own.
  @Test
  void theDatabaseRejectsEveryWriteThatBreaksTheBalanceEquations() {
    String id = inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();

    assertViolates(id, "balance = 5", "bal_eq");
    assertViolates(id, "credit_balance = 5", "bal_eq");
    assertViolates(id, "inflight_balance = 5", "bal_if_eq");
    assertViolates(id, "inflight_debit_balance = 5", "bal_if_eq");
    assertViolates(id, "credit_balance = -1, balance = -1", "bal_credit_nonneg");
    assertViolates(id, "debit_balance = -1, balance = 1", "bal_debit_nonneg");
    assertViolates(
        id, "inflight_credit_balance = -1, inflight_balance = -1", "bal_inflight_credit_nonneg");
    assertViolates(
        id, "inflight_debit_balance = -1, inflight_balance = 1", "bal_inflight_debit_nonneg");

    // balance and inflight_balance themselves may go negative (given a declared floor, V107.1).
    sqlUnchecked(
        "UPDATE ledger.balances SET debit_balance = 7, balance = -7, inflight_debit_balance = 3,"
            + " inflight_balance = -3"
            + " FROM (SELECT set_config('jblink.balance_floors', ?, true)) AS floors"
            + " WHERE balance_id = ?",
        "{\"" + id + "\": null}",
        id);
    assertThat(query("SELECT balance::text FROM ledger.balances WHERE balance_id = ?", id))
        .containsExactly("-7");
  }

  @Test
  void precisionMustBePositiveAndOnceFixedNeverChanges() {
    String unset =
        inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();
    assertViolates(unset, "precision = 0", "bal_precision_positive");

    // D-15: the first transaction may fix an unset precision; afterwards it is immutable.
    sqlUnchecked("UPDATE ledger.balances SET precision = 100 WHERE balance_id = ?", unset);
    assertThatThrownBy(
            () -> sql("UPDATE ledger.balances SET precision = 1000 WHERE balance_id = ?", unset))
        .hasMessageContaining("precision");
    assertThatThrownBy(
            () -> sql("UPDATE ledger.balances SET precision = NULL WHERE balance_id = ?", unset))
        .hasMessageContaining("precision");
  }

  @Test
  void currencyNeverChangesAfterCreation() {
    String id = inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();
    assertThatThrownBy(
            () -> sql("UPDATE ledger.balances SET currency = 'EUR' WHERE balance_id = ?", id))
        .hasMessageContaining("currency");
    sqlUnchecked("UPDATE ledger.balances SET currency = 'USD' WHERE balance_id = ?", id);
  }

  @Test
  void allocationStrategyIsOneOfTheThree() {
    String id = inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();
    assertViolates(id, "allocation_strategy = 'fifo'", "allocation_strategy");
    sqlUnchecked(
        "UPDATE ledger.balances SET allocation_strategy = 'PROPORTIONAL' WHERE balance_id = ?", id);
  }

  // D-10: an indicator and currency are unique per tenant, not globally.
  @Test
  void indicatorAndCurrencyAreUniquePerTenant() {
    String glA = "general_ledger_id:" + tenantA;
    String glB = "general_ledger_id:" + tenantB;
    inTenant(tenantA, () -> balances.saveAndFlush(indicatorBalance(glA, "@World", "USD")));

    assertThatThrownBy(() ->
            inTenant(tenantA, () -> balances.saveAndFlush(indicatorBalance(glA, "@World", "USD"))))
        .hasMessageContaining("uq_indicator_currency");
    inTenant(tenantA, () -> balances.saveAndFlush(indicatorBalance(glA, "@World", "EUR")));
    inTenant(tenantB, () -> balances.saveAndFlush(indicatorBalance(glB, "@World", "USD")));
    // Balances without an indicator never collide.
    inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA)));
    inTenant(tenantA, () -> balances.saveAndFlush(newBalance(ledgerA)));

    assertThat(
            inTenant(
                tenantA,
                () -> balances.findByLedgerIdAndIndicatorAndCurrency(glA, "@World", "USD")))
        .isPresent();
    assertThat(
            inTenant(
                tenantB,
                () -> balances.findByLedgerIdAndIndicatorAndCurrency(glB, "@World", "EUR")))
        .isEmpty();
  }

  @Test
  void aBalanceMustReferenceAnExistingLedger() {
    assertThatThrownBy(
            () -> inTenant(tenantA, () -> balances.saveAndFlush(newBalance("ldg_missing"))))
        .hasMessageContaining("ledger");
  }

  // 10 §6: RLS isolation for the new table.
  @Test
  void tenantsCannotSeeOrChangeEachOthersBalances() {
    String b = inTenant(tenantB, () -> balances.saveAndFlush(newBalance(ledgerB))).getBalanceId();

    inTenant(
        tenantA,
        () -> {
          assertThat(balances.findByBalanceId(b)).isEmpty();
          assertThat(balances.count()).isZero();
          balances.deleteAll();
          return null;
        });
    assertThat(inTenant(tenantB, () -> balances.findByBalanceId(b))).isPresent();
    assertThat(
            query(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.balances'::regclass"))
        .containsExactly("true,true");
    assertThat(
            query(
                "SELECT count(*)::text FROM pg_policies WHERE schemaname = 'ledger'"
                    + " AND tablename = 'balances' AND policyname = 'tenant_isolation'"))
        .containsExactly("1");
  }

  private BalanceEntity newBalance(String ledgerId) {
    return new BalanceEntity("bln_" + UUID.randomUUID(), ledgerId, "USD");
  }

  private BalanceEntity indicatorBalance(String ledgerId, String indicator, String currency) {
    BalanceEntity e = new BalanceEntity("bln_" + UUID.randomUUID(), ledgerId, currency);
    e.setIndicator(indicator);
    return e;
  }

  private void assertViolates(String balanceId, String set, String constraint) {
    assertThatThrownBy(
            () -> sql("UPDATE ledger.balances SET " + set + " WHERE balance_id = ?", balanceId))
        .hasMessageContaining(constraint);
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static void sqlUnchecked(String sql, String... args) {
    try {
      sql(sql, args);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void sql(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }

  private static List<String> query(String sql, String... args) {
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
