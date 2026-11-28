package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 08 §4, D-2: every ledger, balance and transaction write commits an {@code INDEX} outbox event
 * naming its document (and a transaction's balances), and a metadata update a refresh event that is
 * deduplicated per tenant, collection and id while undelivered. No INDEX dispatcher is registered
 * here, so the events stay pending for inspection.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class SearchIndexEventsIT {

  static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired MetadataService metadata;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("index", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void aCreatedLedgerAndBalanceEachWriteAnIndexEvent() {
    String balance = balance();
    assertThat(events("ledgers", ledger))
        .singleElement()
        .satisfies(e -> {
          assertThat(e).containsEntry("mode", "upsert").containsEntry("document_id", ledger);
          assertThat(e).containsEntry("dependencies", "");
        });
    assertThat(events("balances", balance))
        .singleElement()
        .satisfies(e -> assertThat(e).containsEntry("mode", "upsert"));
  }

  @Test
  void aTransactionNamesItsBalancesAsDependencies() {
    String src = balance();
    String dst = balance();
    Transaction t =
        as(() -> transactions.submit(txn(src, dst, "ref-" + java.util.UUID.randomUUID())))
            .transaction();
    assertThat(events("transactions", t.transactionId()))
        .singleElement()
        .satisfies(e ->
            assertThat(e).containsEntry("dependencies", "balances:" + src + ",balances:" + dst));
  }

  @Test
  void aFailedWriteLeavesNoIndexEvent() throws SQLException {
    String src = balance();
    String dst = balance();
    String reference = "dup-" + java.util.UUID.randomUUID();
    as(() -> transactions.submit(txn(src, dst, reference)));
    long before = count();
    assertThatThrownBy(() ->
            as(() ->
                transactions.submit(
                    TransactionServiceIT.txn("2", src, dst)
                        .reference(reference)
                        .allowOverdraft()
                        .build())))
        .isNotNull();
    assertThat(count()).isEqualTo(before);
  }

  @Test
  void metadataRefreshesAreDeduplicatedWhileOneIsPending() {
    as(() -> metadata.update(ledger, Map.of("a", 1)));
    as(() -> metadata.update(ledger, Map.of("b", 2)));
    List<Map<String, Object>> refreshes =
        events("ledgers", ledger).stream().filter(e -> "refresh".equals(e.get("mode"))).toList();
    assertThat(refreshes).hasSize(1);
  }

  private NewTransaction txn(String src, String dst, String reference) {
    return TransactionServiceIT.txn("1", src, dst).reference(reference).allowOverdraft().build();
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private long count() throws SQLException {
    return rows(
            "SELECT payload::text FROM ledger.outbox_events WHERE tenant_id = ?"
                + " AND event_type = 'INDEX'",
            List.of(tenant))
        .size();
  }

  private List<Map<String, Object>> events(String collection, String id) {
    try {
      return rows(
          "SELECT payload::text FROM ledger.outbox_events WHERE tenant_id = ?"
              + " AND event_type = 'INDEX' AND aggregate_type = ? AND aggregate_id = ? ORDER BY id",
          List.of(tenant, collection, id));
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<Map<String, Object>> rows(String sql, List<String> args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.size(); i++) {
        ps.setString(i + 1, args.get(i));
      }
      List<Map<String, Object>> out = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(JSON.readValue(rs.getString(1), new TypeReference<Map<String, Object>>() {}));
        }
      }
      return out;
    }
  }
}
