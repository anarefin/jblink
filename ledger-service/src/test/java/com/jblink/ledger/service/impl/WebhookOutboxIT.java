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
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Ticket 26 (D-2, CG-3, 04 §8): every ledger change that emits a webhook writes its {@code WEBHOOK}
 * outbox row in its own database transaction, so a change that rolls back leaves no event. The rows
 * carry the event name and the entity id; delivery renders the entity.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, WebhookOutboxIT.Meters.class})
class WebhookOutboxIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MetadataService metadata;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("webhooks", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void creatingALedgerOrABalanceWritesItsCreatedEvent() {
    String balance = balance();

    assertThat(events(ledger)).containsExactly("ledger.created");
    assertThat(payloads(ledger)).singleElement().asString().contains("\"ledger_id\": \"" + ledger);
    assertThat(events(balance)).containsExactly("balance.created");
    assertThat(payloads(balance))
        .singleElement()
        .asString()
        .contains("\"balance_id\": \"" + balance);
  }

  // Indicator auto-create goes through BalanceService.create too (08 §1).
  @Test
  void anIndicatorBalanceCreatedOnTheFlyWritesBalanceCreated() {
    String dst = balance();
    as(() ->
        transactions.record(TransactionServiceIT.txn("1", "@World", dst).allowOverdraft().build()));

    String indicator = as(() -> balances.getByIndicator("@World", "USD")).balanceId();
    assertThat(events(indicator)).containsExactly("balance.created");
  }

  @Test
  void aSyncTransferWritesTransactionApplied() {
    String src = balance();
    String dst = balance();

    Transaction t =
        as(() ->
            transactions.record(TransactionServiceIT.txn("5", src, dst).allowOverdraft().build()));

    assertThat(events(t.transactionId())).containsExactly("transaction.applied");
    assertThat(payloads(t.transactionId()))
        .singleElement()
        .asString()
        .contains("\"transaction_id\": \"" + t.transactionId());
  }

  @Test
  void aSyncHoldWritesTransactionInflight() {
    String src = balance();
    String dst = balance();

    Transaction t =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("5", src, dst).allowOverdraft().inflight().build()));

    assertThat(events(t.transactionId())).containsExactly("transaction.inflight");
  }

  @Test
  void aQueuedTransferWritesTransactionQueued() {
    String src = balance();
    String dst = balance();

    Transaction t =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("5", src, dst).allowOverdraft().skipQueue(false).build()));

    assertThat(events(t.transactionId())).containsExactly("transaction.queued");
  }

  // A rolled-back change leaves no event (D-2).
  @Test
  void aTransferThatFailsLeavesNoEvent() {
    String src = balance();
    String dst = balance();
    String reference = "ref_fails_" + System.nanoTime();

    assertThatThrownBy(() ->
            as(() ->
                transactions.record(
                    TransactionServiceIT.txn("5", src, dst).reference(reference).build())))
        .isNotNull();

    assertThat(eventsWhere("payload->>'event' LIKE 'transaction.%'")).isEmpty();
  }

  @Test
  void aMetadataUpdateWritesEntityMetadataUpdated() {
    String balance = balance();

    as(() -> metadata.update(balance, Map.of("tier", "gold")));

    assertThat(events(balance)).containsExactly("balance.created", "balance.metadata.updated");
    assertThat(payloads(balance).get(1))
        .contains("\"entity_id\": \"" + balance)
        .contains("\"event_id\"");
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private List<String> events(String aggregateId) {
    return query("payload->>'event'", "aggregate_id = ?", aggregateId);
  }

  private List<String> payloads(String aggregateId) {
    return query("payload::text", "aggregate_id = ?", aggregateId);
  }

  private List<String> eventsWhere(String condition) {
    return query("payload->>'event'", condition, null);
  }

  private List<String> query(String column, String condition, String arg) {
    String sql =
        "SELECT "
            + column
            + " FROM ledger.outbox_events WHERE tenant_id = ?"
            + " AND event_type = 'WEBHOOK' AND "
            + condition
            + " ORDER BY id";
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, tenant);
      if (arg != null) {
        ps.setString(2, arg);
      }
      List<String> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
