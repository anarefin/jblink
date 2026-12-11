package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceQueryRepository;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Jledger 14 (Q12, D-114): the hot-balance schema. A balance created with {@code shard_count} gets
 * that many shard rows, the count is immutable, every read sees the aggregate, and the ticket 07
 * floor holds on the aggregate even when single shards are written directly over JDBC.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class HotBalanceSchemaIT {

  @Autowired BalanceRepository balances;
  @Autowired BalanceQueryRepository queries;
  @Autowired TransactionTemplate tx;

  String tenant;
  String ledger;

  @BeforeEach
  void seed() throws SQLException {
    tenant = "tnt_" + UUID.randomUUID();
    ledger = "ldg_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement t =
            c.prepareStatement("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'h')");
        PreparedStatement l =
            c.prepareStatement(
                "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'h')")) {
      t.setString(1, tenant);
      t.executeUpdate();
      l.setString(1, tenant);
      l.setString(2, ledger);
      l.executeUpdate();
    }
  }

  @Test
  void aHotBalanceIsCreatedWithOneRowPerShard() {
    String id = balance(8);
    assertThat(shardNumbers(id)).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
    assertThat(inTenant(() -> balances.findByBalanceId(id).orElseThrow().getShardCount()))
        .isEqualTo(8);
  }

  @Test
  void aShardCountOutsideTheAllowedSetIsRefused() {
    assertThatThrownBy(() -> balance(7)).hasMessageContaining("bal_shard_count");
  }

  @Test
  void theShardCountCannotChangeOnceSet() throws SQLException {
    String id = balance(16);
    try (Connection c = app();
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.balances SET shard_count = 32 WHERE balance_id = ?")) {
      ps.setString(1, id);
      assertThatThrownBy(ps::executeUpdate).hasMessageContaining("shard_count");
    }
  }

  @Test
  void everyReadReturnsTheAggregateAcrossShards() throws SQLException {
    String id = balance(8);
    try (Connection c = app()) {
      credit(c, id, 0, 100);
      credit(c, id, 5, 250);
      shard(
          c,
          id,
          5,
          "inflight_debit_balance = inflight_debit_balance + 40,"
              + " inflight_balance = inflight_balance - 40");
    }
    BalanceEntity b = inTenant(() -> balances.findByBalanceId(id).orElseThrow());
    assertThat(b.getBalance()).isEqualTo(n(350));
    assertThat(b.getCreditBalance()).isEqualTo(n(350));
    assertThat(b.getInflightDebitBalance()).isEqualTo(n(40));
    assertThat(b.getInflightBalance()).isEqualTo(n(-40));
    assertThat(b.getVersion()).isEqualTo(4);

    List<BalanceEntity> listed =
        inTenant(() ->
            queries.find(
                new FilterQuery(
                    List.of(FilterCondition.of("balance_id", FilterOperator.EQ, id)),
                    LogicalOperator.AND,
                    20,
                    0,
                    null,
                    SortOrder.DESC,
                    false)));
    assertThat(listed).singleElement().satisfies(l -> assertThat(l.getBalance()).isEqualTo(n(350)));
  }

  @Test
  void aNonHotBalanceReadsItsOwnRow() {
    String id = balance(null);
    assertThat(shardNumbers(id)).isEmpty();
    BalanceEntity b = inTenant(() -> balances.findByBalanceId(id).orElseThrow());
    assertThat(b.getShardCount()).isNull();
    assertThat(b.getBalance()).isZero();
    assertThat(b.getVersion()).isEqualTo(1);
  }

  // A shard may not go below zero on its own: only when every shard of the balance is locked can
  // the negative part grow, and it never passes the declared floor, so the aggregate cannot either.
  @Test
  void aShardDebitBelowZeroIsRefusedWithoutADeclaredFloor() throws SQLException {
    String id = balance(8);
    try (Connection c = app()) {
      credit(c, id, 0, 100);
      assertThatThrownBy(() -> debit(c, id, 1, 1)).hasMessageContaining("bal_available_floor");
      debit(c, id, 0, 100);
    }
  }

  @Test
  void theDeclaredFloorBoundsTheSumOfOverdrawnShards() throws SQLException {
    String id = balance(8);
    try (Connection c = app()) {
      c.setAutoCommit(false);
      floors(c, "{\"" + id + "\": \"-500\"}");
      debit(c, id, 1, 300);
      debit(c, id, 2, 200);
      c.commit();
      floors(c, "{\"" + id + "\": \"-500\"}");
      assertThatThrownBy(() -> debit(c, id, 3, 1)).hasMessageContaining("bal_available_floor");
      c.rollback();
    }
    assertThat(inTenant(() -> balances.findByBalanceId(id).orElseThrow().getBalance()))
        .isEqualTo(n(-500));
  }

  // Two writers each push a different shard below zero, each within the floor alone but not
  // together: the second waits for the first's shard lock and is refused once it commits.
  @Test
  void concurrentShardOverdraftsCannotTogetherBreachTheFloor() throws Exception {
    String id = balance(8);
    try (Connection a = app();
        Connection b = app()) {
      a.setAutoCommit(false);
      b.setAutoCommit(false);
      floors(a, "{\"" + id + "\": \"-100\"}");
      floors(b, "{\"" + id + "\": \"-100\"}");
      debit(a, id, 1, 80);
      CompletableFuture<Void> second =
          CompletableFuture.runAsync(() -> {
            try {
              debit(b, id, 2, 80);
              b.commit();
            } catch (SQLException e) {
              throw new IllegalStateException(e);
            }
          });
      TimeUnit.MILLISECONDS.sleep(300);
      a.commit();
      assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
          .hasMessageContaining("bal_available_floor");
      b.rollback();
    }
    assertThat(inTenant(() -> balances.findByBalanceId(id).orElseThrow().getBalance()))
        .isEqualTo(n(-80));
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
        c.prepareStatement("SELECT set_config('jblink.balance_floors', ?, true)")) {
      ps.setString(1, json);
      ps.execute();
    }
  }

  private static void credit(Connection c, String id, int shard, long amount) throws SQLException {
    shard(
        c,
        id,
        shard,
        "credit_balance = credit_balance + " + amount + ", balance = balance + " + amount);
  }

  private static void debit(Connection c, String id, int shard, long amount) throws SQLException {
    shard(
        c,
        id,
        shard,
        "debit_balance = debit_balance + " + amount + ", balance = balance - " + amount);
  }

  private static void shard(Connection c, String id, int shard, String set) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "UPDATE ledger.balance_shards SET "
                + set
                + ", version = version + 1"
                + " WHERE balance_id = ? AND shard_no = ?")) {
      ps.setString(1, id);
      ps.setInt(2, shard);
      assertThat(ps.executeUpdate()).isEqualTo(1);
    }
  }

  private List<Integer> shardNumbers(String id) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT shard_no FROM ledger.balance_shards WHERE balance_id = ?"
                    + " AND tenant_id = ? ORDER BY shard_no")) {
      ps.setString(1, id);
      ps.setString(2, tenant);
      try (ResultSet rs = ps.executeQuery()) {
        List<Integer> result = new java.util.ArrayList<>();
        while (rs.next()) {
          result.add(rs.getInt(1));
        }
        return result;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String balance(Integer shardCount) {
    return inTenant(
            () -> {
              BalanceEntity b = new BalanceEntity("bln_" + UUID.randomUUID(), ledger, "USD");
              b.setShardCount(shardCount);
              return balances.saveAndFlush(b);
            })
        .getBalanceId();
  }

  private <T> T inTenant(Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static BigInteger n(long v) {
    return BigInteger.valueOf(v);
  }
}
