package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/**
 * {@code POST /{entity-id}/metadata} against PostgreSQL (05 §9; D-9; TXN-1). Ports Jblink {@code
 * metadata_test.go} ({@code TestMergeMetadata}, {@code TestMergeMetadataDoesNotMutateInputs},
 * {@code TestUpdateMetadata_TransactionIgnoresOverdraftLimit}, {@code
 * TestUpdateMetadata_SequentialUpdatesPreserveEachCommit}, {@code
 * TestUpdateMetadata_ConcurrentUpdatesEachCarryOwnCommit}) and {@code database/metadata_test.go}
 * ({@code TestUpdateTransactionMetadata_ExecutionFlagsStay_RealDB}, {@code
 * TestUpdateLedgerMetadata_ConcurrentKeys_RealDB}).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
@RecordApplicationEvents
class MetadataServiceIT {

  @Autowired MetadataService metadata;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired TenantService tenants;
  @Autowired ApplicationEvents events;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("metadata", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of("base", "1")))).ledgerId();
  }

  // TestMergeMetadata: merge with existing values; override existing values.
  @Test
  void aLedgerPatchIsMergedOverTheStoredKeys() {
    assertThat(update(ledger, Map.of("new", "value")))
        .isEqualTo(Map.of("base", "1", "new", "value"));
    assertThat(update(ledger, Map.of("base", "2"))).isEqualTo(Map.of("base", "2", "new", "value"));
    assertThat(as(() -> ledgers.get(ledger)).metaData())
        .isEqualTo(Map.of("base", "2", "new", "value"));
  }

  // TestMergeMetadata: merge with empty current; nested values replace whole (shallow merge).
  @Test
  void aBalancePatchIsMergedShallowly() {
    String id = balance(Map.of());
    assertThat(update(id, Map.of("nested", Map.of("a", 1))))
        .isEqualTo(Map.of("nested", Map.of("a", 1)));
    Map<String, Object> merged =
        update(id, Map.of("nested", Map.of("b", 2), "n", new BigDecimal("1.50")));
    assertThat(merged).containsEntry("nested", Map.of("b", 2));
    assertThat(merged.get("n")).isEqualTo(new BigDecimal("1.50"));
    assertThat(as(() -> balances.get(id, false)).metaData())
        .containsEntry("nested", Map.of("b", 2));
    assertThat(as(() -> balances.get(id, false)).version()).isEqualTo(1);
  }

  // TestMergeMetadataDoesNotMutateInputs.
  @Test
  void thePatchIsNotModified() {
    Map<String, Object> patch = new HashMap<>(Map.of("b", 2, "inflight", true));
    String txn = transaction(Map.of("a", 1)).transactionId();
    update(txn, patch);
    assertThat(patch).isEqualTo(Map.of("b", 2, "inflight", true));
  }

  // TestUpdateMetadata_TransactionIgnoresOverdraftLimit; ExecutionFlagsStay_RealDB (D-9).
  @Test
  void aTransactionPatchCannotChangeTheServerOwnedFlags() throws SQLException {
    Transaction t = transaction(Map.of("k", "v"));
    Map<String, Object> patch = new LinkedHashMap<>();
    patch.put("tag", "vip");
    patch.put("overdraft_limit", new BigDecimal("1000"));
    patch.put("allow_overdraft", false);
    patch.put("inflight", true);
    patch.put("atomic", true);

    Map<String, Object> merged = update(t.transactionId(), patch);

    assertThat(merged).isEqualTo(Map.of("k", "v", "allow_overdraft", true, "tag", "vip"));
    Transaction after = as(() -> queries.get(t.transactionId()));
    assertThat(after.metaData()).isEqualTo(merged);
    assertThat(after.allowOverdraft()).isTrue();
    assertThat(after.inflight()).isFalse();
    assertThat(after.atomic()).isFalse();
    assertThat(after.overdraftLimit()).isEqualByComparingTo(t.overdraftLimit());
    assertThat(after.hash()).isEqualTo(t.hash());
    assertThat(after.preciseAmount()).isEqualTo(t.preciseAmount());
    assertThat(after.status()).isEqualTo(t.status());
  }

  // TXN-1: the trigger still refuses any other change.
  @Test
  void theImmutabilityTriggerStillGuardsTheOtherColumns() {
    String txn = transaction(Map.of()).transactionId();
    assertThatThrownBy(() ->
            superuser("UPDATE ledger.transactions SET amount = 2 WHERE transaction_id = ?", txn))
        .hasMessageContaining("immutable");
  }

  // Jblink UpdateTransactionMetadata: the rows whose parent it is take the patch too.
  @Test
  void childRowsOfATransactionAreMergedToo() throws SQLException {
    Transaction parent = transaction(Map.of());
    String child = "txn_" + UUID.randomUUID();
    superuser(
        "INSERT INTO ledger.transactions (tenant_id, transaction_id, parent_transaction,"
            + " source, destination, reference, amount, precise_amount, currency, status,"
            + " effective_date) VALUES (?, ?, ?, ?, ?, ?, 1, 100, 'USD', 'APPLIED', now())",
        tenant,
        child,
        parent.transactionId(),
        parent.source(),
        parent.destination(),
        parent.reference() + "_q");

    assertThat(update(parent.transactionId(), Map.of("tag", "x")))
        .containsEntry("tag", "x")
        .containsEntry("allow_overdraft", true);
    assertThat(as(() -> queries.get(child)).metaData()).isEqualTo(Map.of("tag", "x"));
    assertThat(update(child, Map.of("only", "child")))
        .isEqualTo(Map.of("tag", "x", "only", "child"));
    assertThat(as(() -> queries.get(parent.transactionId())).metaData()).doesNotContainKey("only");
  }

  // TestUpdateMetadata_ConcurrentUpdatesEachCarryOwnCommit; ConcurrentKeys_RealDB.
  @Test
  void concurrentUpdatesOfOneEntityKeepEveryKey() throws Exception {
    String txn = transaction(Map.of()).transactionId();
    for (String id : List.of(ledger, balance(Map.of("base", "1")), txn)) {
      int updates = 16;
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Map<String, Object>>> results = new ArrayList<>();
      try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        for (int i = 0; i < updates; i++) {
          String key = "step" + i;
          results.add(
              pool.submit(() -> {
                start.await();
                return TenantContext.callAs(tenant, () -> metadata.update(id, Map.of(key, "s")));
              }));
        }
        start.countDown();
      }
      for (int i = 0; i < updates; i++) {
        // Each reply is the row this statement stored: its own key, never lost.
        assertThat(results.get(i).get()).containsEntry("step" + i, "s");
      }
      Map<String, Object> stored = update(id, Map.of());
      for (int i = 0; i < updates; i++) {
        assertThat(stored).containsEntry("step" + i, "s");
      }
    }
  }

  @Test
  void eachCommittedUpdatePublishesTheHookEvent() {
    String id = balance(Map.of("base", "1"));
    update(id, Map.of("k", "v"));

    assertThat(events.stream(MetadataUpdated.class))
        .singleElement()
        .satisfies(e -> {
          assertThat(e.eventName()).isEqualTo("balance.metadata.updated");
          assertThat(e.tenantId()).isEqualTo(tenant);
          assertThat(e.entityId()).isEqualTo(id);
          assertThat(e.patch()).isEqualTo(Map.of("k", "v"));
          assertThat(e.metaData()).isEqualTo(Map.of("base", "1", "k", "v"));
        });
  }

  @Test
  void anUnknownOrOtherTenantsEntityIsNotFound() {
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    String theirs =
        TenantContext.callAs(other, () -> ledgers.create(new NewLedger("x", Map.of())).ledgerId());
    for (String id : List.of(theirs, "ldg_missing", "bln_missing", "txn_missing")) {
      assertCode(() -> update(id, Map.of("k", "v")), ErrorCode.META_ENTITY_NOT_FOUND);
    }
    assertThat(TenantContext.callAs(other, () -> ledgers.get(theirs)).metaData()).isEmpty();
    assertThat(events.stream(MetadataUpdated.class)).isEmpty();
  }

  @Test
  void theIdDecidesTheEntityBeforeAnyLookup() {
    assertCode(() -> update("bulk_123", Map.of()), ErrorCode.META_UNSUPPORTED_ENTITY);
    assertCode(() -> update("txn_", Map.of()), ErrorCode.META_INVALID_ENTITY_ID);
  }

  private Map<String, Object> update(String id, Map<String, Object> patch) {
    return as(() -> metadata.update(id, patch));
  }

  private String balance(Map<String, Object> meta) {
    return as(() ->
            balances.create(new NewBalance(ledger, "USD", null, null, null, false, "FIFO", meta)))
        .balanceId();
  }

  private Transaction transaction(Map<String, Object> meta) {
    String src = balance(Map.of());
    String dst = balance(Map.of());
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal("1"),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "test",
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
                meta)));
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static void superuser(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }
}
