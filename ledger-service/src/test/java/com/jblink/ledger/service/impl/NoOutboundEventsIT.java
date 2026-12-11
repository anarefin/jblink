package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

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
 * jledger ticket 03 (Q13): Jblink no longer pushes to tenant URLs, so no ledger change writes a
 * {@code WEBHOOK} or {@code HOOK} outbox row. The former writers hand their events to {@code
 * LedgerEventSink}, which discards them until ticket 10 writes {@code ledger_events}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, NoOutboundEventsIT.Meters.class})
class NoOutboundEventsIT {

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
    tenant = tenants.create(NewTenant.named("no-push", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void creatingALedgerOrABalanceWritesNoTenantEvent() {
    balance();

    assertThat(outboundTypes()).isEmpty();
  }

  @Test
  void syncTransfersHoldsAndIndicatorsWriteNoTenantEvent() {
    String src = balance();
    String dst = balance();

    as(() ->
        transactions.record(TransactionServiceIT.txn("1", "@World", dst).allowOverdraft().build()));
    as(() -> transactions.record(TransactionServiceIT.txn("5", src, dst).allowOverdraft().build()));
    as(() ->
        transactions.record(
            TransactionServiceIT.txn("5", src, dst).allowOverdraft().inflight().build()));

    assertThat(outboundTypes()).isEmpty();
  }

  @Test
  void aQueuedTransferWritesNoTenantEvent() {
    String src = balance();
    String dst = balance();

    Transaction t =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("5", src, dst).allowOverdraft().skipQueue(false).build()));

    assertThat(outboundTypes()).isEmpty();
    assertThat(types(t.transactionId())).doesNotContain("WEBHOOK", "HOOK");
  }

  @Test
  void aMetadataUpdateWritesNoTenantEvent() {
    String balance = balance();

    as(() -> metadata.update(balance, Map.of("tier", "gold")));

    assertThat(outboundTypes()).isEmpty();
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  /** The tenant's outbox rows that would push to a tenant URL. */
  private List<String> outboundTypes() {
    return query("event_type IN ('WEBHOOK', 'HOOK')", null);
  }

  /** The event types of the outbox rows whose aggregate is {@code aggregateId}. */
  private List<String> types(String aggregateId) {
    return query("aggregate_id = ?", aggregateId);
  }

  private List<String> query(String condition, String arg) {
    String sql =
        "SELECT event_type FROM ledger.outbox_events WHERE tenant_id = ? AND "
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
