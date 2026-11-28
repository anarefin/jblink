package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.HookEntity;
import com.jblink.ledger.persistence.repository.HookRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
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

/** 02 §2.12, 02 §3, 10 §6: {@code hooks} is under the RLS template (ticket 27). */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class HookIsolationIT {

  @Autowired HookRepository hooks;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String hookB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    hookB = "hook_" + UUID.randomUUID();
    asSuperuser(
        "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    asSuperuser(
        "INSERT INTO ledger.hooks (tenant_id, hook_id, name, url, type)"
            + " VALUES (?, ?, 'b', 'http://b.example/hook', 'POST_TRANSACTION')",
        tenantB,
        hookB);
  }

  @Test
  void tenantACannotSeeUpdateOrDeleteTenantBHooks() {
    inTenant(
        tenantA,
        () -> {
          assertThat(hooks.findByHookId(hookB)).isEmpty();
          assertThat(hooks.findAllByOrderByIdAsc()).isEmpty();
          assertThat(hooks.findActive("POST_TRANSACTION")).isEmpty();
          assertThat(hooks.recordRun(hookB, Instant.now(), true)).isZero();
          assertThat(hooks.deleteByHookId(hookB)).isZero();
          return null;
        });
    assertThat(superuserQuery("SELECT name FROM ledger.hooks WHERE hook_id = ?", hookB))
        .containsExactly("b");
    assertThat(inTenant(tenantB, () -> hooks.findByHookId(hookB))).isPresent();
  }

  @Test
  void savedHooksBelongToTheBoundTenantWithTheTableDefaults() {
    String id = "hook_" + UUID.randomUUID();
    HookEntity saved =
        inTenant(
            tenantA,
            () ->
                hooks.saveAndFlush(
                    new HookEntity(id, "a", "http://a.example", "PRE_TRANSACTION", true, 30, 3)));
    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    assertThat(saved.getCreatedAt()).isNotNull();
    assertThat(inTenant(tenantA, () -> hooks.findActive("PRE_TRANSACTION")))
        .extracting(HookEntity::getHookId)
        .containsExactly(id);
    assertThat(inTenant(tenantB, () -> hooks.findByHookId(id))).isEmpty();
  }

  @Test
  void recordRunSetsLastRunAndOnlyASuccessSetsLastSuccess() {
    Instant first = Instant.parse("2026-11-28T10:00:00Z");
    Instant second = Instant.parse("2026-11-28T10:05:00Z");
    inTenant(tenantB, () -> hooks.recordRun(hookB, first, true));
    inTenant(tenantB, () -> hooks.recordRun(hookB, second, false));

    HookEntity row = inTenant(tenantB, () -> hooks.findByHookId(hookB)).orElseThrow();
    assertThat(row.getLastRun()).isEqualTo(second);
    assertThat(row.getLastSuccess()).isEqualTo(first);
  }

  @Test
  void theRawRuntimeRoleSeesNoHooks() throws SQLException {
    try (Connection c =
            DriverManager.getConnection(
                LedgerContainers.jdbcUrl(),
                LedgerContainers.APP_USER,
                LedgerContainers.APP_PASSWORD);
        ResultSet rs = c.createStatement().executeQuery("SELECT count(*) FROM ledger.hooks")) {
      rs.next();
      assertThat(rs.getLong(1)).isZero();
    }
  }

  @Test
  void hooksCarryTheRlsTemplate() {
    assertThat(
            superuserQuery(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.hooks'::regclass"))
        .containsExactly("true,true");
    assertThat(
            superuserQuery(
                "SELECT count(*)::text FROM pg_policies WHERE schemaname = 'ledger'"
                    + " AND tablename = 'hooks' AND policyname = 'tenant_isolation'"))
        .containsExactly("1");
  }

  @Test
  void theTableRefusesAnUnknownTypeARetryCountAboveTenAndATimeoutAboveSixty() {
    assertThatThrownBy(() ->
            asSuperuser(
                "INSERT INTO ledger.hooks (tenant_id, hook_id, name, url, type, timeout_seconds)"
                    + " VALUES (?, ?, 'x', 'http://x', 'PRE_TRANSACTION', 61)",
                tenantA,
                "hook_" + UUID.randomUUID()))
        .hasMessageContaining("check constraint");
    assertThatThrownBy(() ->
            asSuperuser(
                "INSERT INTO ledger.hooks (tenant_id, hook_id, name, url, type)"
                    + " VALUES (?, ?, 'x', 'http://x', 'SOMETIMES')",
                tenantA,
                "hook_" + UUID.randomUUID()))
        .hasMessageContaining("check constraint");
    assertThatThrownBy(() ->
            asSuperuser(
                "INSERT INTO ledger.hooks (tenant_id, hook_id, name, url, type, retry_count)"
                    + " VALUES (?, ?, 'x', 'http://x', 'PRE_TRANSACTION', 11)",
                tenantA,
                "hook_" + UUID.randomUUID()))
        .hasMessageContaining("check constraint");
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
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
