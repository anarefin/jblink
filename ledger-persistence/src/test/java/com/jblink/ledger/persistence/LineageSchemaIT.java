package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.LineageMappingRow;
import com.jblink.ledger.persistence.repository.LineageRepository;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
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
 * Ticket 37 schema (02 §2.14; 10 §6): {@code lineage_mappings} is under forced RLS, a mapping is
 * seen only by its tenant, an upsert keeps one row per (balance, provider) and its {@code
 * created_at}, and the identity must exist.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class LineageSchemaIT {

  @Autowired LineageRepository lineage;
  @Autowired OutboxEventRepository outbox;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String identity;
  String balance;
  String shadow;
  String otherShadow;
  String aggregate;

  @BeforeEach
  void rows() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    String ledger = "ldg_" + UUID.randomUUID();
    identity = "idt_" + UUID.randomUUID();
    balance = "bln_" + UUID.randomUUID();
    shadow = "bln_" + UUID.randomUUID();
    otherShadow = "bln_" + UUID.randomUUID();
    aggregate = "bln_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection()) {
      exec(
          c,
          "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')",
          tenantA,
          tenantB);
      exec(
          c,
          "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'l')",
          tenantA,
          ledger);
      exec(
          c,
          "INSERT INTO ledger.identity (tenant_id, identity_id) VALUES (?, ?)",
          tenantA,
          identity);
      for (String b : List.of(balance, shadow, otherShadow, aggregate)) {
        exec(
            c,
            "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency) VALUES (?, ?, ?, 'USD')",
            tenantA,
            b,
            ledger);
      }
    }
  }

  @Test
  void lineageMappingsAreUnderForcedRls() {
    assertThat(
            query(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.lineage_mappings'::regclass"))
        .containsExactly("true,true");
  }

  @Test
  void aMappingIsUpsertedOncePerProviderAndSeenOnlyByItsTenant() {
    inTenant(tenantA, () -> lineage.upsertMapping(balance, "stripe", shadow, aggregate, identity));
    inTenant(
        tenantA, () -> lineage.upsertMapping(balance, "paypal", otherShadow, aggregate, identity));
    List<LineageMappingRow> first = inTenant(tenantA, () -> lineage.mappings(balance));
    inTenant(tenantA, () -> lineage.upsertMapping(balance, "stripe", shadow, aggregate, identity));

    List<LineageMappingRow> mappings = inTenant(tenantA, () -> lineage.mappings(balance));
    assertThat(mappings)
        .extracting(LineageMappingRow::provider)
        .containsExactly("stripe", "paypal");
    assertThat(mappings).isEqualTo(first);
    assertThat(mappings.getFirst().shadowBalanceId()).isEqualTo(shadow);
    assertThat(mappings.getFirst().aggregateBalanceId()).isEqualTo(aggregate);
    assertThat(mappings.getFirst().identityId()).isEqualTo(identity);
    assertThat(inTenant(tenantB, () -> lineage.mappings(balance))).isEmpty();
    assertThat(
            query(
                "SELECT tenant_id FROM ledger.lineage_mappings WHERE balance_id = '"
                    + balance
                    + "'"))
        .containsOnly(tenantA);
  }

  @Test
  void aMappingNeedsAnExistingIdentity() {
    assertThatThrownBy(() ->
            inTenant(
                tenantA,
                () -> lineage.upsertMapping(balance, "stripe", shadow, aggregate, "idt_missing")))
        .hasMessageContaining("lineage_mappings_identity_id_fkey");
  }

  @Test
  void earlierUnfinishedLineageEventsOfABalanceAreFound() {
    long credit =
        inTenant(
            tenantA,
            () ->
                outbox.insert(
                    "LINEAGE",
                    "lineage",
                    "txn_1",
                    "txn_1",
                    Map.of("source_balance_id", "bln_world", "destination_balance_id", balance),
                    5));
    long debit =
        inTenant(
            tenantA,
            () ->
                outbox.insert(
                    "LINEAGE",
                    "lineage",
                    "txn_2",
                    "txn_2",
                    Map.of("source_balance_id", balance, "destination_balance_id", "bln_m"),
                    5));

    assertThat(inTenant(tenantA, () -> lineage.hasEarlierUnfinished(debit, balance))).isTrue();
    assertThat(inTenant(tenantA, () -> lineage.hasEarlierUnfinished(credit, balance))).isFalse();
    assertThat(inTenant(tenantB, () -> lineage.hasEarlierUnfinished(debit, balance))).isFalse();
    execAsSuperuser("UPDATE ledger.outbox_events SET status = 'completed' WHERE id = " + credit);
    assertThat(inTenant(tenantA, () -> lineage.hasEarlierUnfinished(debit, balance))).isFalse();
    // Item 14: a parked (failed) older event never blocks the balance's later lineage.
    execAsSuperuser("UPDATE ledger.outbox_events SET status = 'failed' WHERE id = " + credit);
    assertThat(inTenant(tenantA, () -> lineage.hasEarlierUnfinished(debit, balance))).isFalse();
    execAsSuperuser("UPDATE ledger.outbox_events SET status = 'processing' WHERE id = " + credit);
    assertThat(inTenant(tenantA, () -> lineage.hasEarlierUnfinished(debit, balance))).isTrue();
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private void inTenant(String tenant, Runnable work) {
    inTenant(
        tenant,
        () -> {
          work.run();
          return null;
        });
  }

  private static void exec(Connection c, String sql, String... params) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) {
        ps.setString(i + 1, params[i]);
      }
      ps.executeUpdate();
    }
  }

  private static void execAsSuperuser(String sql) {
    try (Connection c = LedgerContainers.superuserConnection()) {
      exec(c, sql);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> out = new ArrayList<>();
      while (rs.next()) {
        out.add(rs.getString(1));
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
