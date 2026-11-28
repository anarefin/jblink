package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.IdentityEntity;
import com.jblink.ledger.persistence.repository.IdentityQueryRepository;
import com.jblink.ledger.persistence.repository.IdentityRepository;
import com.jblink.ledger.persistence.repository.MetadataRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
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
 * Ticket 29 schema (02 §2.3, §3; 08 §7; 10 §6): identities carry the RLS template, tenants cannot
 * read, filter, change or delete each other's identities, and a balance naming an identity blocks
 * its deletion.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class IdentitySchemaIT {

  @Autowired IdentityRepository identities;
  @Autowired IdentityQueryRepository queries;
  @Autowired MetadataRepository metadata;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String identityA;
  String identityB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    identityA = "idt_" + UUID.randomUUID();
    identityB = "idt_" + UUID.randomUUID();
    sql("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    sql(
        "INSERT INTO ledger.identity (tenant_id, identity_id, first_name, country)"
            + " VALUES (?, ?, 'Ann', 'NG'), (?, ?, 'Bob', 'NG')",
        tenantA,
        identityA,
        tenantB,
        identityB);
  }

  @Test
  void identityCarriesTheRlsTemplate() {
    assertThat(
            query(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.identity'::regclass"))
        .containsExactly("true,true");
    assertThat(
            query(
                "SELECT count(*) FROM pg_policies WHERE schemaname = 'ledger'"
                    + " AND tablename = 'identity' AND policyname = 'tenant_isolation'"))
        .containsExactly("1");
  }

  @Test
  void anOrganisationNeedsNoPersonalName() {
    String id = "idt_" + UUID.randomUUID();
    IdentityEntity entity = new IdentityEntity(id);
    entity.setOrganizationName("Acme Ltd");

    IdentityEntity saved = inTenant(tenantA, () -> identities.saveAndFlush(entity));

    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    assertThat(saved.getFirstName()).isNull();
    assertThat(saved.getMetaData()).isEmpty();
  }

  @Test
  void tenantsCannotSeeFilterChangeOrDeleteEachOthersIdentities() {
    inTenant(
        tenantA,
        () -> {
          assertThat(identities.findByIdentityId(identityB)).isEmpty();
          assertThat(identities.findByIdentityIdForUpdate(identityB)).isEmpty();
          assertThat(identities.findByIdentityId(identityA)).isPresent();
          assertThat(identities.deleteByIdentityId(identityB)).isZero();
          assertThat(metadata.mergeIdentity(identityB, Map.of("k", "v"))).isEmpty();
          FilterQuery ng =
              new FilterQuery(
                  List.of(FilterCondition.of("country", FilterOperator.EQ, "NG")),
                  LogicalOperator.AND,
                  10,
                  0,
                  null,
                  SortOrder.DESC,
                  true);
          assertThat(queries.find(ng))
              .extracting(IdentityEntity::getIdentityId)
              .containsExactly(identityA);
          assertThat(queries.count(ng)).isEqualTo(1);
          return null;
        });

    assertThat(query("SELECT first_name FROM ledger.identity WHERE identity_id = ?", identityB))
        .containsExactly("Bob");
    assertThat(
            query("SELECT meta_data::text FROM ledger.identity WHERE identity_id = ?", identityB))
        .containsExactly("{}");
  }

  @Test
  void aTransactionWithoutATenantSeesNoIdentities() {
    Long count = tx.execute(s -> identities.count());
    assertThat(count).isZero();
  }

  @Test
  void aMetadataMergeNeverTouchesTokenizedFields() throws SQLException {
    sql(
        "UPDATE ledger.identity SET meta_data = '{\"tokenized_fields\": {\"first_name\": true}}'"
            + " WHERE identity_id = ?",
        identityA);

    Map<String, Object> merged =
        inTenant(
            tenantA,
            () ->
                metadata
                    .mergeIdentity(
                        identityA, Map.of("tier", "gold", "tokenized_fields", Map.of("x", true)))
                    .orElseThrow());

    assertThat(merged)
        .containsEntry("tier", "gold")
        .containsEntry("tokenized_fields", Map.of("first_name", true));
  }

  @Test
  void aBalanceNamingAnIdentityBlocksItsDeletion() throws SQLException {
    String ledger = "ldg_" + UUID.randomUUID();
    sql(
        "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'l')",
        tenantA,
        ledger);
    sql(
        "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency, identity_id)"
            + " VALUES (?, ?, ?, 'USD', ?)",
        tenantA,
        "bln_" + UUID.randomUUID(),
        ledger,
        identityA);

    assertThatThrownBy(() -> inTenant(tenantA, () -> identities.deleteByIdentityId(identityA)))
        .hasMessageContaining("balances_identity_id_fkey");
    assertThatThrownBy(() ->
            sql(
                "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency,"
                    + " identity_id) VALUES (?, ?, ?, 'EUR', 'idt_missing')",
                tenantA,
                "bln_" + UUID.randomUUID(),
                ledger))
        .hasMessageContaining("balances_identity_id_fkey");
  }

  @Test
  void anUnreferencedIdentityIsHardDeleted() {
    assertThat(inTenant(tenantA, () -> identities.deleteByIdentityId(identityA))).isEqualTo(1);
    assertThat(query("SELECT count(*) FROM ledger.identity WHERE identity_id = ?", identityA))
        .containsExactly("0");
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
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
