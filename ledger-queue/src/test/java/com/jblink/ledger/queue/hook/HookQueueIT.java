package com.jblink.ledger.queue.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewHook;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 27 over real Redis and PostgreSQL (08 §2, 07 §3): the active hooks per (tenant, type) are
 * cached under a tenant-prefixed key for at most 5 minutes and evicted by every change; pre hooks
 * are queued on {@code ledger:q:hook} when a transfer is applied, and each {@code HOOK} outbox row
 * of a post hook is delivered there with its body rendered from the committed transaction.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.outbox.poll-interval=200ms"
    })
@Import(LedgerContainersConfiguration.class)
class HookQueueIT {

  static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired HookService hooks;
  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired RedissonClient redisson;

  String tenant;
  String other;

  @BeforeEach
  void tenants() {
    tenant = tenants.create(NewTenant.named("hook-queue", null)).tenant().tenantId();
    other = tenants.create(NewTenant.named("hook-queue-other", null)).tenant().tenantId();
  }

  @Test
  void activeHooksAreCachedUnderATenantKeyForAtMostFiveMinutes() {
    Hook on = hook(tenant, "on", HookType.PRE_TRANSACTION, true);
    hook(tenant, "off", HookType.PRE_TRANSACTION, false);

    assertThat(as(tenant, () -> hooks.active(HookType.PRE_TRANSACTION)))
        .extracting(Hook::hookId)
        .containsExactly(on.hookId());

    String key = RedisKeys.activeHooks(tenant, "PRE_TRANSACTION");
    assertThat(key).startsWith("ledger:" + tenant + ":");
    String cached = redisson.<String>getBucket(key, StringCodec.INSTANCE).get();
    assertThat(cached).contains(on.hookId());
    long ttl = redisson.getBucket(key, StringCodec.INSTANCE).remainTimeToLive();
    assertThat(ttl).isPositive().isLessThanOrEqualTo(Duration.ofMinutes(5).toMillis());
    // Served from the cache: the same hooks, decoded.
    assertThat(as(tenant, () -> hooks.active(HookType.PRE_TRANSACTION))).containsExactly(on);
  }

  @Test
  void aChangeEvictsOnlyThatTenantsEntriesSoTheNextTransactionSeesIt() {
    Hook first = hook(tenant, "first", HookType.POST_TRANSACTION, true);
    as(tenant, () -> hooks.active(HookType.POST_TRANSACTION));
    as(tenant, () -> hooks.active(HookType.PRE_TRANSACTION));
    as(other, () -> hooks.active(HookType.POST_TRANSACTION));

    as(
        tenant,
        () -> hooks.update(first.hookId(), newHook("first", HookType.POST_TRANSACTION, false)));

    assertThat(exists(RedisKeys.activeHooks(tenant, "POST_TRANSACTION"))).isFalse();
    assertThat(exists(RedisKeys.activeHooks(tenant, "PRE_TRANSACTION"))).isFalse();
    assertThat(exists(RedisKeys.activeHooks(other, "POST_TRANSACTION"))).isTrue();
    assertThat(as(tenant, () -> hooks.active(HookType.POST_TRANSACTION))).isEmpty();
  }

  @Test
  void preAndPostHooksOfAnAppliedTransferAreQueuedForTheirHooksOnly() {
    Hook pre = hook(tenant, "pre", HookType.PRE_TRANSACTION, true);
    Hook post = hook(tenant, "post", HookType.POST_TRANSACTION, true);
    hook(other, "other-post", HookType.POST_TRANSACTION, true);

    Transaction t = transfer();

    List<Map<String, String>> entries =
        await()
            .atMost(Duration.ofSeconds(20))
            .until(() -> entriesFor(t.transactionId()), e -> e.size() >= 2);
    assertThat(entries).hasSize(2);
    Map<String, String> preEntry = entry(entries, "PRE_TRANSACTION");
    assertThat(preEntry)
        .containsEntry(HookStream.TENANT_ID, tenant)
        .containsEntry(HookStream.HOOK_ID, pre.hookId())
        .containsEntry(HookStream.ATTEMPT, "1");
    Map<String, String> postEntry = entry(entries, "POST_TRANSACTION");
    assertThat(postEntry)
        .containsEntry(HookStream.TENANT_ID, tenant)
        .containsEntry(HookStream.HOOK_ID, post.hookId());
    JsonNode body = JSON.readTree(postEntry.get(HookStream.BODY));
    assertThat(body.get("transaction_id").asString()).isEqualTo(t.transactionId());
    assertThat(body.get("hook_type").asString()).isEqualTo("POST_TRANSACTION");
    assertThat(body.get("data").get("status").asString()).isEqualTo("APPLIED");
  }

  private Transaction transfer() {
    String ledger = as(tenant, () -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    String src = balance(ledger);
    String dst = balance(ledger);
    return as(
        tenant,
        () ->
            transactions.record(
                new NewTransaction(
                    new BigDecimal("5"),
                    null,
                    100,
                    "hq_" + UUID.randomUUID(),
                    "hooks",
                    "USD",
                    src,
                    dst,
                    true,
                    BigDecimal.ZERO,
                    false,
                    false,
                    true,
                    null,
                    null,
                    null,
                    null,
                    Map.of())));
  }

  private String balance(String ledger) {
    return as(
            tenant,
            () ->
                balances.create(
                    new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private List<Map<String, String>> entriesFor(String transactionId) {
    return redisson
        .<String, String>getStream(RedisKeys.Global.hookStream(), StringCodec.INSTANCE)
        .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
        .values()
        .stream()
        .filter(e -> transactionId.equals(e.get(HookStream.TRANSACTION_ID)))
        .toList();
  }

  private static Map<String, String> entry(List<Map<String, String>> entries, String type) {
    return entries.stream()
        .filter(e -> type.equals(e.get(HookStream.HOOK_TYPE)))
        .findFirst()
        .orElseThrow();
  }

  private boolean exists(String key) {
    return redisson.getBucket(key, StringCodec.INSTANCE).isExists();
  }

  private Hook hook(String tenantId, String name, HookType type, boolean active) {
    return as(tenantId, () -> hooks.create(newHook(name, type, active)));
  }

  private static NewHook newHook(String name, HookType type, boolean active) {
    return new NewHook(name, "http://hooks.example/" + name, type.name(), active, null, null);
  }

  private static <T> T as(String tenantId, Supplier<T> work) {
    return TenantContext.callAs(tenantId, work::get);
  }
}
