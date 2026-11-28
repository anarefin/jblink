package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.persistence.repository.OutboxRelayRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 13 schema (02 §2.15; 10 §6): outbox events are written by {@code ledger_app} under RLS and
 * stay invisible to other tenants, while the {@code ledger_admin} relay sees every tenant's events.
 * A dedup key is unique per tenant and type while undelivered.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class OutboxSchemaIT {

  @Autowired OutboxEventRepository events;
  @Autowired OutboxRelayRepository relay;
  @Autowired TransactionTemplate tx;

  @Autowired
  @Qualifier(AdminDatabase.TRANSACTION_MANAGER)
  PlatformTransactionManager adminTx;

  String tenantA;
  String tenantB;

  @BeforeEach
  void tenants() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')")) {
      ps.setString(1, tenantA);
      ps.setString(2, tenantB);
      ps.executeUpdate();
    }
  }

  // 10 §6: RLS on the new table.
  @Test
  void tenantsCannotSeeEachOthersEventsButTheRelayCan() {
    String key = "txn_" + UUID.randomUUID();
    inTenant(tenantB, () -> insert(key));

    assertThat(appCount(tenantA, key)).isZero();
    assertThat(appCount(tenantB, key)).isEqualTo(1);
    assertThat(
            query(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.outbox_events'::regclass"))
        .containsExactly("true,true");
    // The tenant comes from app.tenant_id, never from the caller.
    assertThat(query("SELECT tenant_id FROM ledger.outbox_events WHERE dedup_key = '" + key + "'"))
        .containsExactly(tenantB);

    var claimed =
        new TransactionTemplate(adminTx)
            .execute(s -> relay.claimDue(List.of("ENQUEUE"), 10_000, Duration.ofSeconds(30)));
    try {
      assertThat(claimed).anySatisfy(e -> assertThat(e.dedupKey()).isEqualTo(key));
    } finally {
      new TransactionTemplate(adminTx)
          .executeWithoutResult(s -> relay.release(claimed.stream().map(e -> e.id()).toList()));
    }
  }

  @Test
  void anUndeliveredDedupKeyIsUniquePerTenantAndType() {
    String key = "txn_" + UUID.randomUUID();
    inTenant(tenantA, () -> insert(key));

    assertThatThrownBy(() -> inTenant(tenantA, () -> insert(key)))
        .hasMessageContaining("outbox_events_dedup_idx");
    // Another tenant may use the same key.
    assertThat(inTenant(tenantB, () -> insert(key))).isPositive();
  }

  @Test
  void anEventWithoutABoundTenantIsRefused() {
    assertThatThrownBy(() -> tx.execute(s -> insert("txn_" + UUID.randomUUID())))
        .isInstanceOf(RuntimeException.class);
  }

  private long insert(String key) {
    return events.insert("ENQUEUE", "balance", "bln_x", key, Map.of("k", "v"), 5);
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static long appCount(String tenant, String key) {
    try (Connection c =
            DriverManager.getConnection(
                LedgerContainers.jdbcUrl(),
                LedgerContainers.APP_USER,
                LedgerContainers.APP_PASSWORD);
        PreparedStatement bind =
            c.prepareStatement("SELECT set_config('app.tenant_id', ?, false)");
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM ledger.outbox_events WHERE dedup_key = ?")) {
      bind.setString(1, tenant);
      bind.execute();
      ps.setString(1, key);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> out = new java.util.ArrayList<>();
      while (rs.next()) {
        out.add(rs.getString(1));
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
