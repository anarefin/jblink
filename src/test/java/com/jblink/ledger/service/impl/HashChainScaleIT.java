package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 10 §5 phase 6 exit: chain verification passes after sealing 1M rows. Tagged {@code slow}: run it
 * with {@code ./gradlew :ledger-service:slowTest}. The rows are bulk-inserted as the superuser
 * (triggers off, so no journal rows on insert); sealing and verification go through the service as
 * {@code ledger_app}, exactly as the job and {@code verify-chain} do.
 */
@Tag("slow")
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import(LedgerContainersConfiguration.class)
class HashChainScaleIT {

  static final int ROWS = 1_000_000;
  static final int BATCH = 1000;

  @Autowired HashChainService chain;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;

  @Test
  void verificationPassesAfterSealingOneMillionRows() throws SQLException {
    String ledger = ledgers.create(new NewLedger("scale", Map.of())).ledgerId();
    String run = UUID.randomUUID().toString().substring(0, 8);
    insertRows(run, balance(ledger), balance(ledger));

    Instant cutoff = Instant.parse("2999-01-01T00:00:00Z");
    long base = chain.status(cutoff).headSeq();
    long backlog = chain.status(cutoff).backlog();
    long sealed = 0;
    for (int n; (n = chain.seal(cutoff, BATCH)) > 0; ) {
      sealed += n;
    }
    assertThat(sealed).isEqualTo(backlog).isGreaterThanOrEqualTo(ROWS);

    ChainReport report = chain.verify();
    assertThat(report.verified()).as(String.valueOf(report.reason())).isTrue();
    assertThat(report.lastSeq()).isEqualTo(base + sealed);
  }

  private String balance(String ledger) {
    return balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
  }

  private static void insertRows(String run, String source, String destination)
      throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("SET LOCAL session_replication_role = replica");
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              """
              INSERT INTO ledger.transactions
                (transaction_id, source, destination, reference, amount, precise_amount,
                 precision, currency, status, created_at, effective_date)
              SELECT ? || g, ?, ?, ? || g, (g % 997) + 0.5, ((g % 997) * 100) + 50, 100, 'USD',
                     'APPLIED', timestamptz '2026-01-01 00:00:00+00' + g * interval '1 microsecond',
                     timestamptz '2026-01-01 00:00:00+00'
              FROM generate_series(1, ?) g
              """)) {
        ps.setString(1, "txn_scale_" + run + "_");
        ps.setString(2, source);
        ps.setString(3, destination);
        ps.setString(4, "ref_scale_" + run + "_");
        ps.setInt(5, ROWS);
        assertThat(ps.executeUpdate()).isEqualTo(ROWS);
      }
      c.commit();
    }
  }
}
