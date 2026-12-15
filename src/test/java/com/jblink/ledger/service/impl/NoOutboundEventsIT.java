package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * jledger ticket 03 (Q13): Jblink no longer pushes to client URLs, so no ledger change writes a
 * {@code WEBHOOK} or {@code HOOK} outbox row. The former writers hand their events to {@code
 * LedgerEventSink}, which writes them to {@code ledger_events} since ticket 10.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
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

  String ledger;

  @BeforeEach
  void setUp() {
    ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
  }

  @Test
  void creatingALedgerOrABalanceWritesNoOutboundEvent() {
    balance();

    assertThat(outboundTypes()).isEmpty();
  }

  @Test
  void syncTransfersHoldsAndIndicatorsWriteNoOutboundEvent() {
    String src = balance();
    String dst = balance();

    transactions.record(TransactionServiceIT.txn("1", "@World", dst).allowOverdraft().build());
    transactions.record(TransactionServiceIT.txn("5", src, dst).allowOverdraft().build());
    transactions.record(
        TransactionServiceIT.txn("5", src, dst).allowOverdraft().inflight().build());

    assertThat(outboundTypes()).isEmpty();
  }

  @Test
  void aQueuedTransferWritesNoOutboundEvent() {
    String src = balance();
    String dst = balance();

    Transaction t =
        transactions.record(
            TransactionServiceIT.txn("5", src, dst).allowOverdraft().skipQueue(false).build());

    assertThat(outboundTypes()).isEmpty();
    assertThat(types(t.transactionId())).doesNotContain("WEBHOOK", "HOOK");
  }

  @Test
  void aMetadataUpdateWritesNoOutboundEvent() {
    String balance = balance();

    metadata.update(balance, Map.of("tier", "gold"));

    assertThat(outboundTypes()).isEmpty();
  }

  private String balance() {
    return balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
  }

  /** The outbox rows that would push to a client URL. */
  private List<String> outboundTypes() {
    return query("event_type IN ('WEBHOOK', 'HOOK')", null);
  }

  /** The event types of the outbox rows whose aggregate is {@code aggregateId}. */
  private List<String> types(String aggregateId) {
    return query("aggregate_id = ?", aggregateId);
  }

  private List<String> query(String condition, String arg) {
    String sql = "SELECT event_type FROM ledger.outbox_events WHERE " + condition + " ORDER BY id";
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      if (arg != null) {
        ps.setString(1, arg);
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
}
