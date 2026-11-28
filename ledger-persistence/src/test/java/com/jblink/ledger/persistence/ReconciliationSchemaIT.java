package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.ExternalTransactionRow;
import com.jblink.ledger.persistence.entity.MatchingRuleRow;
import com.jblink.ledger.persistence.repository.ExternalTransactionRepository;
import com.jblink.ledger.persistence.repository.MatchingRuleRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 35 schema (02 §2.13; 10 §6): the reconciliation tables are under forced RLS, an upload's
 * rows and a tenant's matching rules are invisible to other tenants, and statement ids are unique
 * only within one upload.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class ReconciliationSchemaIT {

  static final List<String> TABLES =
      List.of(
          "external_transactions",
          "matching_rules",
          "reconciliations",
          "matches",
          "unmatched",
          "reconciliation_progress");

  @Autowired ExternalTransactionRepository externals;
  @Autowired MatchingRuleRepository rules;
  @Autowired TransactionTemplate tx;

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

  @Test
  void everyReconciliationTableIsUnderForcedRls() {
    for (String table : TABLES) {
      assertThat(
              query(
                  "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                      + " WHERE oid = 'ledger."
                      + table
                      + "'::regclass"))
          .as(table)
          .containsExactly("true,true");
    }
  }

  @Test
  void anUploadsRowsAreStoredInBatchesAndSeenOnlyByItsTenant() {
    String upload = "upload_" + UUID.randomUUID();
    List<ExternalTransactionRow> rows = new ArrayList<>();
    IntStream.range(0, 2_500)
        .forEach(i ->
            rows.add(
                new ExternalTransactionRow(
                    "ext_" + i,
                    new BigDecimal("100.123456789012345678"),
                    "ref_" + i,
                    "USD",
                    "row " + i,
                    Instant.parse("2024-01-01T10:00:00Z"))));

    inTenant(tenantB, () -> externals.insert(upload, "bank", rows));

    assertThat(inTenant(tenantB, () -> externals.countByUpload(upload))).isEqualTo(2_500);
    assertThat(inTenant(tenantA, () -> externals.countByUpload(upload))).isZero();
    assertThat(
            query(
                "SELECT tenant_id || '|' || amount || '|' || source FROM"
                    + " ledger.external_transactions WHERE upload_id = '"
                    + upload
                    + "' AND id = 'ext_7'"))
        .containsExactly(tenantB + "|100.123456789012345678|bank");
  }

  @Test
  void aStatementIdIsUniqueOnlyWithinOneUpload() {
    ExternalTransactionRow row =
        new ExternalTransactionRow(
            "ext_dup", BigDecimal.ONE, "r", "USD", "d", Instant.parse("2024-01-01T00:00:00Z"));
    String upload = "upload_" + UUID.randomUUID();

    assertThatThrownBy(
            () -> inTenant(tenantA, () -> externals.insert(upload, "s", List.of(row, row))))
        .hasMessageContaining("external_transactions_pkey");
    assertThat(inTenant(tenantA, () -> externals.countByUpload(upload))).isZero();
    inTenant(tenantA, () -> externals.insert("upload_" + UUID.randomUUID(), "s", List.of(row)));
    inTenant(tenantB, () -> externals.insert(upload, "s", List.of(row)));
  }

  @Test
  void aMatchingRuleIsReadUpdatedAndDeletedOnlyByItsTenant() {
    String id = "rule_" + UUID.randomUUID();
    MatchingRuleRow created =
        inTenant(tenantA, () -> rules.insert(id, "n", "d", "[{\"field\":\"amount\"}]"));
    assertThat(created.ruleId()).isEqualTo(id);
    assertThat(created.criteria()).contains("\"field\"");

    assertThat(inTenant(tenantB, () -> rules.find(id))).isEmpty();
    assertThat(inTenant(tenantB, () -> rules.update(id, "x", null, "[]"))).isEmpty();
    assertThat(inTenant(tenantB, () -> rules.delete(id))).isZero();

    MatchingRuleRow updated =
        inTenant(tenantA, () -> rules.update(id, "n2", null, "[]")).orElseThrow();
    assertThat(updated.name()).isEqualTo("n2");
    assertThat(updated.description()).isNull();
    assertThat(updated.createdAt()).isEqualTo(created.createdAt());
    assertThat(updated.updatedAt()).isAfter(created.updatedAt());
    assertThat(inTenant(tenantA, () -> rules.delete(id))).isEqualTo(1);
    assertThat(inTenant(tenantA, () -> rules.find(id))).isEmpty();
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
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
