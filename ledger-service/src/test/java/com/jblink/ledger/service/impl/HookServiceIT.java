package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.HookCache;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.NewHook;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 27 (05 §12, 02 §2.12, 08 §2, 07 §3, §11): hook CRUD in PostgreSQL per tenant, the
 * read-through cache of active hooks and its eviction after every committed change, and the audit
 * log. Ports the scenarios of Jblink {@code internal/hooks/manager_test.go TestListHooks}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, HookServiceIT.Cache.class})
@ExtendWith(OutputCaptureExtension.class)
class HookServiceIT {

  /** An in-memory {@link HookCache} that remembers every eviction. */
  static class MemoryHookCache implements HookCache {
    final Map<String, List<Hook>> entries = new ConcurrentHashMap<>();
    final List<String> evictions = new CopyOnWriteArrayList<>();

    @Override
    public Optional<List<Hook>> get(String tenantId, HookType type) {
      return Optional.ofNullable(entries.get(tenantId + ":" + type));
    }

    @Override
    public void put(String tenantId, HookType type, List<Hook> hooks) {
      entries.put(tenantId + ":" + type, hooks);
    }

    @Override
    public void evict(String tenantId) {
      evictions.add(tenantId);
      entries.keySet().removeIf(k -> k.startsWith(tenantId + ":"));
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Cache {
    @Bean
    MemoryHookCache hookCache() {
      return new MemoryHookCache();
    }
  }

  @Autowired HookService hooks;
  @Autowired TenantService tenants;
  @Autowired MemoryHookCache cache;
  @Autowired TransactionTemplate tx;

  String tenant;
  String other;

  @BeforeEach
  void tenants() {
    tenant = tenants.create(NewTenant.named("hooks", null)).tenant().tenantId();
    other = tenants.create(NewTenant.named("hooks-other", null)).tenant().tenantId();
  }

  @Test
  void createStoresTheHookWithAHookIdAndTheDefaults() {
    Hook created =
        as(tenant, () -> hooks.create(newHook("audit", "PRE_TRANSACTION", null, null, null)));

    assertThat(created.hookId()).startsWith("hook_");
    assertThat(created.active()).isTrue();
    assertThat(created.timeout()).isEqualTo(30);
    assertThat(created.retryCount()).isEqualTo(3);
    assertThat(created.createdAt()).isNotNull();
    assertThat(created.lastRun()).isNull();
    assertThat(created.lastSuccess()).isNull();
    assertThat(as(tenant, () -> hooks.get(created.hookId()))).isEqualTo(created);
  }

  @Test
  void anInvalidHookIsRefusedWithHookInvalidAndNothingIsStored() {
    assertThatThrownBy(
            () -> as(tenant, () -> hooks.create(newHook("bad", "PRE_TRANSACTION", null, null, 11))))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.HOOK_INVALID));
    assertThat(as(tenant, () -> hooks.list(null))).isEmpty();
  }

  @Test
  void updateReplacesTheDefinitionButKeepsIdCreationTimeAndRunHistory() {
    Hook created = as(tenant, () -> hooks.create(newHook("v1", "PRE_TRANSACTION", true, 10, 1)));
    as(
        tenant,
        () -> {
          hooks.recordRun(created.hookId(), true);
          return null;
        });

    Hook updated =
        as(
            tenant,
            () ->
                hooks.update(
                    created.hookId(),
                    new NewHook("v2", "https://v2.example/h", "POST_TRANSACTION", false, 5, 0)));

    assertThat(updated.hookId()).isEqualTo(created.hookId());
    assertThat(updated.createdAt()).isEqualTo(created.createdAt());
    assertThat(updated.name()).isEqualTo("v2");
    assertThat(updated.url()).isEqualTo("https://v2.example/h");
    assertThat(updated.type()).isEqualTo(HookType.POST_TRANSACTION);
    assertThat(updated.active()).isFalse();
    assertThat(updated.timeout()).isEqualTo(5);
    assertThat(updated.retryCount()).isZero();
    assertThat(updated.lastRun()).isNotNull();
    assertThat(updated.lastSuccess()).isNotNull();
  }

  @Test
  void deleteRemovesTheHook() {
    Hook created =
        as(tenant, () -> hooks.create(newHook("gone", "PRE_TRANSACTION", null, null, null)));

    as(
        tenant,
        () -> {
          hooks.delete(created.hookId());
          return null;
        });

    assertNotFound(() -> hooks.get(created.hookId()));
  }

  @Test
  void anUnknownHookIsHookNotFound() {
    assertNotFound(() -> hooks.get("hook_missing"));
    assertNotFound(
        () -> hooks.update("hook_missing", newHook("x", "PRE_TRANSACTION", null, null, null)));
    assertNotFound(() -> {
      hooks.delete("hook_missing");
      return null;
    });
  }

  // Jblink TestListHooks: empty type returns all, each type filter, empty registry.
  @Test
  void listReturnsAllHooksOrThoseOfOneType() {
    assertThat(as(tenant, () -> hooks.list(null))).isEmpty();
    Hook pre = as(tenant, () -> hooks.create(newHook("pre", "PRE_TRANSACTION", null, null, null)));
    Hook post =
        as(tenant, () -> hooks.create(newHook("post", "POST_TRANSACTION", null, null, null)));

    assertThat(as(tenant, () -> hooks.list(null)))
        .extracting(Hook::hookId)
        .containsExactly(pre.hookId(), post.hookId());
    assertThat(as(tenant, () -> hooks.list(HookType.PRE_TRANSACTION)))
        .extracting(Hook::hookId)
        .containsExactly(pre.hookId());
    assertThat(as(tenant, () -> hooks.list(HookType.POST_TRANSACTION)))
        .extracting(Hook::hookId)
        .containsExactly(post.hookId());
  }

  // 07 §3: one tenant never sees, changes or deletes another tenant's hooks.
  @Test
  void anotherTenantsHooksAreInvisible() {
    Hook mine =
        as(tenant, () -> hooks.create(newHook("mine", "POST_TRANSACTION", null, null, null)));

    assertThat(as(other, () -> hooks.list(null))).isEmpty();
    assertThat(as(other, () -> hooks.active(HookType.POST_TRANSACTION))).isEmpty();
    assertThat(as(other, () -> hooks.find(mine.hookId()))).isEmpty();
    assertNotFound(other, () -> hooks.get(mine.hookId()));
    assertNotFound(
        other,
        () -> {
          hooks.delete(mine.hookId());
          return null;
        });
    assertThat(as(tenant, () -> hooks.get(mine.hookId()))).isNotNull();
  }

  @Test
  void activeHooksAreReadThroughTheCacheAndOnlyActiveOnesAreListed() {
    Hook on = as(tenant, () -> hooks.create(newHook("on", "PRE_TRANSACTION", true, null, null)));
    as(tenant, () -> hooks.create(newHook("off", "PRE_TRANSACTION", false, null, null)));

    assertThat(as(tenant, () -> hooks.active(HookType.PRE_TRANSACTION)))
        .extracting(Hook::hookId)
        .containsExactly(on.hookId());
    assertThat(cache.get(tenant, HookType.PRE_TRANSACTION)).isPresent();

    // A row changed behind the service's back is not seen until the entry is evicted.
    sql("UPDATE ledger.hooks SET active = false WHERE hook_id = ?", on.hookId());
    assertThat(as(tenant, () -> hooks.active(HookType.PRE_TRANSACTION))).hasSize(1);
  }

  // 08 §2: every create, update and delete evicts the tenant's entries once it has committed.
  @Test
  void everyChangeEvictsTheTenantsCacheAfterCommit() {
    as(tenant, () -> hooks.active(HookType.POST_TRANSACTION));
    int before = evictionsOf(tenant);

    Hook created =
        as(tenant, () -> hooks.create(newHook("a", "POST_TRANSACTION", null, null, null)));
    assertThat(evictionsOf(tenant)).isEqualTo(before + 1);
    assertThat(as(tenant, () -> hooks.active(HookType.POST_TRANSACTION))).hasSize(1);

    as(
        tenant,
        () -> hooks.update(created.hookId(), newHook("a", "POST_TRANSACTION", false, null, null)));
    assertThat(evictionsOf(tenant)).isEqualTo(before + 2);
    assertThat(as(tenant, () -> hooks.active(HookType.POST_TRANSACTION))).isEmpty();

    as(
        tenant,
        () -> {
          hooks.delete(created.hookId());
          return null;
        });
    assertThat(evictionsOf(tenant)).isEqualTo(before + 3);
  }

  @Test
  void aChangeThatRollsBackEvictsNothing() {
    int before = evictionsOf(tenant);

    TenantContext.callAs(
        tenant,
        () ->
            tx.execute(s -> {
              hooks.create(newHook("rolled-back", "PRE_TRANSACTION", null, null, null));
              s.setRollbackOnly();
              return null;
            }));

    assertThat(evictionsOf(tenant)).isEqualTo(before);
    assertThat(as(tenant, () -> hooks.list(null))).isEmpty();
  }

  @Test
  void recordRunSetsLastRunAndLastSuccessOnlyOnSuccess() {
    Hook created =
        as(tenant, () -> hooks.create(newHook("runs", "PRE_TRANSACTION", null, null, null)));

    as(
        tenant,
        () -> {
          hooks.recordRun(created.hookId(), false);
          return null;
        });
    Hook failed = as(tenant, () -> hooks.get(created.hookId()));
    assertThat(failed.lastRun()).isNotNull();
    assertThat(failed.lastSuccess()).isNull();

    as(
        tenant,
        () -> {
          hooks.recordRun(created.hookId(), true);
          return null;
        });
    assertThat(as(tenant, () -> hooks.get(created.hookId())).lastSuccess()).isNotNull();
  }

  // 07 §11: create, update and delete are audited, with ids only (never the URL).
  @Test
  void changesAreWrittenToTheAuditLog(CapturedOutput output) {
    Hook created =
        as(
            tenant,
            () ->
                hooks.create(
                    new NewHook(
                        "audited",
                        "https://secret-host.example/t0k3n",
                        "PRE_TRANSACTION",
                        null,
                        null,
                        null)));
    as(
        tenant,
        () ->
            hooks.update(
                created.hookId(), newHook("audited", "PRE_TRANSACTION", null, null, null)));
    as(
        tenant,
        () -> {
          hooks.delete(created.hookId());
          return null;
        });

    assertThat(output.getAll())
        .contains("audit event=hook.created")
        .contains("audit event=hook.updated")
        .contains("audit event=hook.deleted")
        .contains("hook_id=" + created.hookId())
        .doesNotContain("t0k3n");
  }

  static NewHook newHook(
      String name, String type, Boolean active, Integer timeout, Integer retryCount) {
    return new NewHook(name, "http://hooks.example/" + name, type, active, timeout, retryCount);
  }

  private int evictionsOf(String tenantId) {
    return (int) cache.evictions.stream().filter(tenantId::equals).count();
  }

  private void assertNotFound(Supplier<?> call) {
    assertNotFound(tenant, call);
  }

  private static void assertNotFound(String tenantId, Supplier<?> call) {
    assertThatThrownBy(() -> as(tenantId, call))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.HOOK_NOT_FOUND));
  }

  private static void sql(String statement, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(statement)) {
      ps.setString(1, arg);
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static <T> T as(String tenantId, Supplier<T> work) {
    return TenantContext.callAs(tenantId, work::get);
  }
}
