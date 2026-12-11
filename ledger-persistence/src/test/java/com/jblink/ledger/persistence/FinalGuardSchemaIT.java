package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.ProcessedMessageRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket jledger 07 (Q7, D-54): Postgres is the final guard. These tests bypass the application and
 * write as {@code ledger_app} over plain JDBC, proving that the database alone refuses a balance
 * pushed below its floor, a duplicate {@code (tenant_id, reference)} and a stream message recorded
 * twice.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class FinalGuardSchemaIT {

  @Autowired BalanceRepository balances;
  @Autowired BalanceWriteRepository balanceWrites;
  @Autowired ProcessedMessageRepository processed;
  @Autowired TransactionTemplate tx;

  String tenant;
  String ledger;

  @BeforeEach
  void seed() throws SQLException {
    tenant = "tnt_" + UUID.randomUUID();
    ledger = "ldg_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement t =
            c.prepareStatement("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'g')");
        PreparedStatement l =
            c.prepareStatement(
                "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'g')")) {
      t.setString(1, tenant);
      t.executeUpdate();
      l.setString(1, tenant);
      l.setString(2, ledger);
      l.executeUpdate();
    }
  }

  @Test
  void aDebitBelowZeroIsRefusedWhenNoFloorIsDeclared() throws SQLException {
    String id = balance();
    try (Connection c = app()) {
      assertThatThrownBy(() -> debit(c, id, 1))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("bal_available_floor")
          .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23514"));
    }
    assertThat(available(id)).isZero();
  }

  @Test
  void aDeclaredOverdraftFloorIsHonouredAndNotOneUnitBeyond() throws SQLException {
    String id = balance();
    try (Connection c = app()) {
      c.setAutoCommit(false);
      floors(c, "{\"" + id + "\": \"-500\"}");
      debit(c, id, 500);
      c.commit();
      floors(c, "{\"" + id + "\": \"-500\"}");
      assertThatThrownBy(() -> debit(c, id, 1)).hasMessageContaining("bal_available_floor");
      c.rollback();
    }
    assertThat(available(id)).isEqualTo(-500);
  }

  @Test
  void anUnlimitedFloorAllowsAnyDebitButOnlyForTheNamedBalance() throws SQLException {
    String id = balance();
    String other = balance();
    try (Connection c = app()) {
      c.setAutoCommit(false);
      floors(c, "{\"" + id + "\": null}");
      debit(c, id, 1_000_000);
      assertThatThrownBy(() -> debit(c, other, 1)).hasMessageContaining("bal_available_floor");
      c.rollback();
    }
  }

  // An overdrawn balance may still be credited, or have a hold committed (available unchanged).
  @Test
  void writesThatDoNotLowerAvailableAlwaysPass() throws SQLException {
    String id = balance();
    try (Connection c = app()) {
      c.setAutoCommit(false);
      floors(c, "{\"" + id + "\": null}");
      debit(c, id, 100);
      c.commit();
      // A credit to an overdrawn balance, with no floor declared.
      update(c, id, "credit_balance = credit_balance + 10, balance = balance + 10");
      c.commit();
    }
    assertThat(available(id)).isEqualTo(-90);
  }

  // The floor checks available = balance - inflight_debit_balance (FundsCheck), so a hold counts.
  @Test
  void anInflightDebitCountsAgainstTheFloor() throws SQLException {
    String id = balance();
    try (Connection c = app()) {
      assertThatThrownBy(
              () ->
                  update(
                      c,
                      id,
                      "inflight_debit_balance = inflight_debit_balance + 1,"
                          + " inflight_balance = inflight_balance - 1"))
          .hasMessageContaining("bal_available_floor");
    }
  }

  @Test
  void theRepositoryDeclaresFloorsForItsOwnUpdate() {
    String id = balance();
    BalanceEntity b = inTenant(() -> balances.findByBalanceId(id).orElseThrow());
    Map<String, BigInteger> floors = new HashMap<>();
    floors.put(id, BigInteger.valueOf(-30));
    int rows =
        inTenant(
            () -> {
              balanceWrites.declareFloors(floors);
              return balanceWrites.updateAmounts(
                  id, b.getVersion(), BigInteger.ZERO, n(30), BigInteger.ZERO, BigInteger.ZERO, null);
            });
    assertThat(rows).isEqualTo(1);
    assertThat(available(id)).isEqualTo(-30);
  }

  @Test
  void aDuplicateReferenceIsRefusedPerTenant() throws SQLException {
    String src = balance();
    String dst = balance();
    String reference = "ref_" + UUID.randomUUID();
    try (Connection c = app()) {
      floors(c, "{\"" + src + "\": null}");
      insertTransaction(c, src, dst, reference);
      assertThatThrownBy(() -> insertTransaction(c, src, dst, reference))
          .hasMessageContaining("uq_txn_reference");
    }
  }

  @Test
  void aStreamMessageIsRecordedOnlyOnce() throws SQLException {
    String key = "txn_" + UUID.randomUUID();
    assertThat(inTenant(() -> processed.record(key, "txn_copy"))).isTrue();
    assertThat(inTenant(() -> processed.record(key, "txn_copy"))).isFalse();
    try (Connection c = app();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.processed_messages (message_key, transaction_id)"
                    + " VALUES (?, 'x')")) {
      ps.setString(1, key);
      assertThatThrownBy(ps::executeUpdate).hasMessageContaining("processed_messages_pkey");
    }
  }

  private Connection app() throws SQLException {
    Connection c =
        DriverManager.getConnection(
            LedgerContainers.jdbcUrl(), LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD);
    try (PreparedStatement bind =
        c.prepareStatement("SELECT set_config('app.tenant_id', ?, false)")) {
      bind.setString(1, tenant);
      bind.execute();
    }
    return c;
  }

  private static void floors(Connection c, String json) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("SELECT set_config('jblink.balance_floors', ?, false)")) {
      ps.setString(1, json);
      ps.execute();
    }
  }

  private static void debit(Connection c, String id, long amount) throws SQLException {
    update(
        c,
        id,
        "debit_balance = debit_balance + " + amount + ", balance = balance - " + amount);
  }

  private static void update(Connection c, String id, String set) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "UPDATE ledger.balances SET " + set + ", version = version + 1 WHERE balance_id = ?")) {
      ps.setString(1, id);
      assertThat(ps.executeUpdate()).isEqualTo(1);
    }
  }

  private static void insertTransaction(Connection c, String src, String dst, String reference)
      throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO ledger.transactions (transaction_id, reference, amount, precise_amount,"
                + " precision, currency, status, source, destination, hash, created_at,"
                + " effective_date) VALUES (?, ?, 1, 100, 100, 'USD', 'APPLIED', ?, ?, 'h',"
                + " now(), now())")) {
      ps.setString(1, "txn_" + UUID.randomUUID());
      ps.setString(2, reference);
      ps.setString(3, src);
      ps.setString(4, dst);
      ps.executeUpdate();
    }
  }

  private long available(String id) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT (balance - inflight_debit_balance)::bigint FROM ledger.balances"
                    + " WHERE balance_id = ?")) {
      ps.setString(1, id);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String balance() {
    return inTenant(
            () -> balances.saveAndFlush(new BalanceEntity("bln_" + UUID.randomUUID(), ledger, "USD")))
        .getBalanceId();
  }

  private <T> T inTenant(Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static BigInteger n(long v) {
    return BigInteger.valueOf(v);
  }
}
