package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.ApiKeyEntity;
import com.jblink.ledger.persistence.repository.ApiKeyRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * 02 §2.11, 02 §3, 10 §6: {@code api_keys} is under RLS for every access except the {@code SECURITY
 * DEFINER} prefix lookup, which works before the tenant is known.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class ApiKeyIsolationIT {

  @Autowired ApiKeyRepository keys;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String prefix;
  String keyB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    prefix = UUID.randomUUID().toString().substring(0, 16);
    keyB = "api_key_" + UUID.randomUUID();
    asSuperuser(
        "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    asSuperuser(
        "INSERT INTO ledger.api_keys (tenant_id, api_key_id, key_hash, key_prefix, name, owner_id,"
            + " scopes, expires_at) VALUES (?, ?, ?, ?, 'b', 'owner', '{ledgers:read}',"
            + " now() + interval '1 day')",
        tenantB,
        keyB,
        "$2a$10$hash-" + UUID.randomUUID(),
        prefix);
  }

  @Test
  void tenantACannotSeeUpdateOrDeleteTenantBKeys() {
    inTenant(
        tenantA,
        () -> {
          assertThat(keys.findByApiKeyId(keyB)).isEmpty();
          assertThat(keys.findByOwnerIdOrderByCreatedAtDesc("owner")).isEmpty();
          assertThat(keys.count()).isZero();
          assertThat(keys.touchLastUsed(keyB, Instant.now())).isZero();
          keys.deleteAll();
          return null;
        });
    assertThat(superuserQuery("SELECT name FROM ledger.api_keys WHERE api_key_id = ?", keyB))
        .containsExactly("b");
    assertThat(inTenant(tenantB, () -> keys.findByApiKeyId(keyB))).isPresent();
  }

  @Test
  void savedKeysBelongToTheBoundTenant() {
    String id = "api_key_" + UUID.randomUUID();
    ApiKeyEntity saved =
        inTenant(
            tenantA,
            () ->
                keys.saveAndFlush(
                    new ApiKeyEntity(
                        id,
                        "$2a$10$other-" + UUID.randomUUID(),
                        "pfx" + UUID.randomUUID().toString().substring(0, 13),
                        "a",
                        "owner",
                        List.of("ledgers:read", "balances:*"),
                        Instant.now().plus(1, ChronoUnit.DAYS))));
    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    assertThat(inTenant(tenantA, () -> keys.findByApiKeyId(id)).orElseThrow().getScopes())
        .containsExactly("ledgers:read", "balances:*");
    assertThat(inTenant(tenantB, () -> keys.findByApiKeyId(id))).isEmpty();
  }

  @Test
  void theDefinerLookupFindsKeysBeforeTheTenantIsKnown() {
    List<ApiKeyEntity> found = tx.execute(s -> keys.findCandidatesByPrefix(prefix));
    assertThat(found)
        .singleElement()
        .satisfies(k -> {
          assertThat(k.getApiKeyId()).isEqualTo(keyB);
          assertThat(k.getTenantId()).isEqualTo(tenantB);
          assertThat(k.getScopes()).containsExactly("ledgers:read");
        });
    List<ApiKeyEntity> none = tx.execute(s -> keys.findCandidatesByPrefix("no-such-prefix!!"));
    assertThat(none).isEmpty();
  }

  @Test
  void theRawRuntimeRoleSeesNoKeysButMayCallTheLookup() throws SQLException {
    try (Connection c = appConnection()) {
      try (ResultSet rs =
          c.createStatement().executeQuery("SELECT count(*) FROM ledger.api_keys")) {
        rs.next();
        assertThat(rs.getLong(1)).isZero();
      }
      try (PreparedStatement ps =
          c.prepareStatement("SELECT api_key_id FROM ledger.find_api_key_by_prefix(?)")) {
        ps.setString(1, prefix);
        try (ResultSet rs = ps.executeQuery()) {
          assertThat(rs.next()).isTrue();
          assertThat(rs.getString(1)).isEqualTo(keyB);
        }
      }
    }
  }

  @Test
  void apiKeysCarryTheRlsTemplate() {
    assertThat(
            superuserQuery(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.api_keys'::regclass"))
        .containsExactly("true,true");
    assertThat(
            superuserQuery(
                "SELECT count(*)::text FROM pg_policies WHERE schemaname = 'ledger'"
                    + " AND tablename = 'api_keys' AND policyname = 'tenant_isolation'"))
        .containsExactly("1");
  }

  @Test
  void keyHashesAreUnique() {
    assertThatThrownBy(() ->
            asSuperuser(
                "INSERT INTO ledger.api_keys (tenant_id, api_key_id, key_hash, key_prefix, name,"
                    + " owner_id, expires_at) SELECT tenant_id, ?, key_hash, key_prefix, name,"
                    + " owner_id, expires_at FROM ledger.api_keys WHERE api_key_id = ?",
                "api_key_" + UUID.randomUUID(),
                keyB))
        .hasMessageContaining("duplicate key");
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
