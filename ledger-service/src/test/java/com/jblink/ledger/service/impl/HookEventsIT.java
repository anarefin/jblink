package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HookQueue;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookCall;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewHook;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 27 (D-12, 03 §4 steps 3 and 9, 08 §2): applying a transaction queues the tenant's active
 * {@code PRE_TRANSACTION} hooks before it runs, without waiting for them, and writes one {@code
 * HOOK} outbox row per active {@code POST_TRANSACTION} hook in the transaction of the ledger write.
 * Hook outcomes never change the transaction.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, HookEventsIT.Fakes.class})
class HookEventsIT {

  /** Records queued calls; can be told to fail like an unreachable Redis. */
  static class RecordingHookQueue implements HookQueue {
    final List<HookCall> calls = new CopyOnWriteArrayList<>();
    volatile boolean down;

    @Override
    public void enqueue(HookCall call) {
      if (down) {
        throw new IllegalStateException("redis is down");
      }
      calls.add(call);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Fakes {
    @Bean
    RecordingHookQueue hookQueue() {
      return new RecordingHookQueue();
    }

    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired HookService hooks;
  @Autowired TransactionService transactions;
  @Autowired InflightService inflight;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RecordingHookQueue queue;

  String tenant;
  String other;
  String ledger;

  @BeforeEach
  void tenants() {
    queue.down = false;
    tenant = tenants.create(NewTenant.named("hook-events", null)).tenant().tenantId();
    other = tenants.create(NewTenant.named("hook-events-other", null)).tenant().tenantId();
    ledger = as(tenant, () -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void aSyncTransferWritesOneHookRowPerActivePostTransactionHook() {
    Hook first = hook(tenant, "first", HookType.POST_TRANSACTION, true);
    Hook second = hook(tenant, "second", HookType.POST_TRANSACTION, true);
    hook(tenant, "inactive", HookType.POST_TRANSACTION, false);
    hook(tenant, "pre", HookType.PRE_TRANSACTION, true);
    hook(other, "other-tenant", HookType.POST_TRANSACTION, true);

    Transaction t = transfer();

    List<JsonNode> rows = hookRows(t.transactionId());
    assertThat(rows)
        .extracting(r -> r.get("hook_id").asString())
        .containsExactlyInAnyOrder(first.hookId(), second.hookId());
    assertThat(rows)
        .allSatisfy(r -> {
          assertThat(r.get("hook_type").asString()).isEqualTo("POST_TRANSACTION");
          assertThat(r.get("transaction_id").asString()).isEqualTo(t.transactionId());
        });
    assertThat(hookRowsOf(other)).isEmpty();
  }

  @Test
  void aTenantWithoutPostTransactionHooksWritesNoHookRow() {
    Transaction t = transfer();

    assertThat(hookRows(t.transactionId())).isEmpty();
  }

  // D-2: a ledger write that rolls back leaves no hook row.
  @Test
  void aTransferThatFailsWritesNoHookRow() {
    hook(tenant, "post", HookType.POST_TRANSACTION, true);
    String src = balance();
    String dst = balance();

    assertThatThrownBy(() ->
            as(tenant, () -> transactions.record(TransactionServiceIT.txn("5", src, dst).build())))
        .isNotNull();

    assertThat(hookRowsOf(tenant)).isEmpty();
  }

  // Post hooks run after execution: a QUEUED parent has not executed yet.
  @Test
  void aQueuedParentWritesNoHookRowAndQueuesNoPreHook() {
    hook(tenant, "post", HookType.POST_TRANSACTION, true);
    hook(tenant, "pre", HookType.PRE_TRANSACTION, true);
    String src = balance();
    String dst = balance();

    Transaction parent =
        as(
            tenant,
            () ->
                transactions.record(
                    TransactionServiceIT.txn("5", src, dst)
                        .allowOverdraft()
                        .skipQueue(false)
                        .build()));

    assertThat(parent.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(hookRows(parent.transactionId())).isEmpty();
    assertThat(callsFor(parent.transactionId())).isEmpty();
  }

  @Test
  void committingAHoldWritesAHookRowForTheCommit() {
    Hook post = hook(tenant, "post", HookType.POST_TRANSACTION, true);
    String src = balance();
    String dst = balance();
    Transaction hold =
        as(
            tenant,
            () ->
                transactions.record(
                    TransactionServiceIT.txn("5", src, dst).allowOverdraft().inflight().build()));

    Transaction commit =
        as(
                tenant,
                () ->
                    inflight.act(
                        new InflightActionRequest(
                            hold.transactionId(), InflightAction.COMMIT, null, null, null, true)))
            .transaction();

    assertThat(hookRows(hold.transactionId()))
        .extracting(r -> r.get("hook_id").asString())
        .containsExactly(post.hookId());
    assertThat(hookRows(commit.transactionId()))
        .extracting(r -> r.get("hook_id").asString())
        .containsExactly(post.hookId());
  }

  @Test
  void applyingATransferQueuesEachActivePreTransactionHookWithTheTransaction() {
    Hook pre = hook(tenant, "pre", HookType.PRE_TRANSACTION, true);
    hook(tenant, "pre-off", HookType.PRE_TRANSACTION, false);
    hook(tenant, "post", HookType.POST_TRANSACTION, true);
    hook(other, "other-pre", HookType.PRE_TRANSACTION, true);

    Transaction t = transfer();

    List<HookCall> calls = callsFor(t.transactionId());
    assertThat(calls)
        .singleElement()
        .satisfies(c -> {
          assertThat(c.tenantId()).isEqualTo(tenant);
          assertThat(c.hookId()).isEqualTo(pre.hookId());
          assertThat(c.type()).isEqualTo(HookType.PRE_TRANSACTION);
          JsonNode body = JSON.readTree(c.body());
          assertThat(body.get("transaction_id").asString()).isEqualTo(t.transactionId());
          assertThat(body.get("hook_type").asString()).isEqualTo("PRE_TRANSACTION");
          assertThat(body.get("timestamp").asString()).isNotBlank();
          assertThat(body.get("data").get("reference").asString()).isEqualTo(t.reference());
          assertThat(body.get("data").get("precise_amount").asLong()).isEqualTo(500L);
        });
  }

  // D-12: a pre-transaction hook that cannot even be queued never fails the transaction.
  @Test
  void aPreHookThatCannotBeQueuedDoesNotFailTheTransfer() {
    hook(tenant, "pre", HookType.PRE_TRANSACTION, true);
    queue.down = true;

    Transaction t = transfer();

    assertThat(t.status()).isEqualTo(TransactionStatus.APPLIED);
  }

  @Test
  void thePostTransactionBodyRendersTheStoredTransaction() {
    Transaction t = transfer();

    JsonNode body =
        JSON.readTree(as(tenant, () -> hooks.body(HookType.POST_TRANSACTION, t.transactionId())));

    assertThat(body.get("transaction_id").asString()).isEqualTo(t.transactionId());
    assertThat(body.get("hook_type").asString()).isEqualTo("POST_TRANSACTION");
    assertThat(body.get("data").get("status").asString()).isEqualTo("APPLIED");
    assertThat(body.get("data").get("transaction_id").asString()).isEqualTo(t.transactionId());
  }

  private Transaction transfer() {
    String src = balance();
    String dst = balance();
    return as(
        tenant,
        () ->
            transactions.record(TransactionServiceIT.txn("5", src, dst).allowOverdraft().build()));
  }

  private Hook hook(String tenantId, String name, HookType type, boolean active) {
    return as(
        tenantId,
        () ->
            hooks.create(
                new NewHook(
                    name, "http://hooks.example/" + name, type.name(), active, null, null)));
  }

  private String balance() {
    return as(
            tenant,
            () ->
                balances.create(
                    new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private List<HookCall> callsFor(String transactionId) {
    return queue.calls.stream().filter(c -> c.transactionId().equals(transactionId)).toList();
  }

  private List<JsonNode> hookRows(String transactionId) {
    return query("tenant_id = ? AND payload->>'transaction_id' = ?", tenant, transactionId);
  }

  private List<JsonNode> hookRowsOf(String tenantId) {
    return query("tenant_id = ?", tenantId);
  }

  private static List<JsonNode> query(String condition, String... args) {
    String sql =
        "SELECT payload::text FROM ledger.outbox_events WHERE event_type = 'HOOK' AND "
            + condition
            + " ORDER BY id";
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      List<JsonNode> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(JSON.readTree(rs.getString(1)));
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static <T> T as(String tenantId, Supplier<T> work) {
    return TenantContext.callAs(tenantId, work::get);
  }
}
