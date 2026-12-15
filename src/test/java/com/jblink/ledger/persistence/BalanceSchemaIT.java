package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * balance row that breaks the balance equations, keeps indicator and currency unique, and keeps
 * currency and a fixed precision immutable.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class BalanceSchemaIT {

  @Autowired BalanceRepository balances;
  @Autowired TransactionTemplate tx;

  String ledgerA;
  String ledgerB;

  @BeforeEach
  void seed() throws SQLException {
    ledgerA = "ldg_" + UUID.randomUUID();
    ledgerB = "ldg_" + UUID.randomUUID();
    sql("INSERT INTO ledger.ledgers (ledger_id, name) VALUES (?, 'a'), (?, 'b')", ledgerA, ledgerB);
  }

  @Test
  void aNewBalanceStartsEmptyAtVersionOneAndKeepsExactAmounts() {
    BalanceEntity saved = inTx(() -> balances.saveAndFlush(newBalance(ledgerA)));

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
    BalanceEntity reread = inTx(() -> balances.findByBalanceId(saved.getBalanceId()).orElseThrow());
    assertThat(reread.getCreditBalance()).isEqualTo(huge);
    assertThat(reread.getBalance()).isEqualTo(huge);
  }

  // BAL-1, BAL-2, BAL-3: each CHECK fires on its own.
  @Test
  void theDatabaseRejectsEveryWriteThatBreaksTheBalanceEquations() {
    String id = inTx(() -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();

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
    String unset = inTx(() -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();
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
    String id = inTx(() -> balances.saveAndFlush(newBalance(ledgerA))).getBalanceId();
    assertThatThrownBy(
            () -> sql("UPDATE ledger.balances SET currency = 'EUR' WHERE balance_id = ?", id))
        .hasMessageContaining("currency");
    sqlUnchecked("UPDATE ledger.balances SET currency = 'USD' WHERE balance_id = ?", id);
  }

  // D-10: an indicator and currency are unique across the ledger.
  @Test
  void indicatorAndCurrencyAreUnique() {
    String world = "@World_" + UUID.randomUUID();
    inTx(() -> balances.saveAndFlush(indicatorBalance(ledgerA, world, "USD")));

    assertThatThrownBy(
            () -> inTx(() -> balances.saveAndFlush(indicatorBalance(ledgerA, world, "USD"))))
        .hasMessageContaining("uq_indicator_currency");
    // Unique across ledgers too.
    assertThatThrownBy(
            () -> inTx(() -> balances.saveAndFlush(indicatorBalance(ledgerB, world, "USD"))))
        .hasMessageContaining("uq_indicator_currency");
    inTx(() -> balances.saveAndFlush(indicatorBalance(ledgerA, world, "EUR")));
    // Balances without an indicator never collide.
    inTx(() -> balances.saveAndFlush(newBalance(ledgerA)));
    inTx(() -> balances.saveAndFlush(newBalance(ledgerA)));

    assertThat(inTx(() -> balances.findByLedgerIdAndIndicatorAndCurrency(ledgerA, world, "USD")))
        .isPresent();
    assertThat(inTx(() -> balances.findByLedgerIdAndIndicatorAndCurrency(ledgerB, world, "EUR")))
        .isEmpty();
  }

  @Test
  void aBalanceMustReferenceAnExistingLedger() {
    assertThatThrownBy(() -> inTx(() -> balances.saveAndFlush(newBalance("ldg_missing"))))
        .hasMessageContaining("ledger");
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

  private <T> T inTx(Supplier<T> work) {
    return tx.execute(s -> work.get());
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
