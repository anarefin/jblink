package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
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
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class HashChainScaleIT {

  static final int ROWS = 1_000_000;
  static final int BATCH = 1000;

  @Autowired HashChainService chain;
  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;

  @Test
  void verificationPassesAfterSealingOneMillionRows() throws SQLException {
    String tenant = tenants.create(NewTenant.named("chain-scale", null)).tenant().tenantId();
    String[] pair =
        TenantContext.callAs(
            tenant,
            () -> {
              String ledger = ledgers.create(new NewLedger("scale", Map.of())).ledgerId();
              return new String[] {balance(ledger), balance(ledger)};
            });
    insertRows(tenant, pair[0], pair[1]);

    Instant cutoff = Instant.parse("2999-01-01T00:00:00Z");
    long sealed =
        TenantContext.callAs(
            tenant,
            () -> {
              long total = 0;
              for (int n; (n = chain.seal(cutoff, BATCH)) > 0; ) {
                total += n;
              }
              return total;
            });
    assertThat(sealed).isEqualTo(ROWS);

    ChainReport report = TenantContext.callAs(tenant, () -> chain.verify());
    assertThat(report.verified()).as(String.valueOf(report.reason())).isTrue();
    assertThat(report.lastSeq()).isEqualTo(ROWS);
  }

  private String balance(String ledger) {
    return balances
        .create(new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of()))
        .balanceId();
  }

  private static void insertRows(String tenant, String source, String destination)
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
                (tenant_id, transaction_id, source, destination, reference, amount, precise_amount,
                 precision, currency, status, created_at, effective_date)
              SELECT ?, ? || g, ?, ?, ? || g, (g % 997) + 0.5, ((g % 997) * 100) + 50, 100, 'USD',
                     'APPLIED', timestamptz '2026-01-01 00:00:00+00' + g * interval '1 microsecond',
                     timestamptz '2026-01-01 00:00:00+00'
              FROM generate_series(1, ?) g
              """)) {
        ps.setString(1, tenant);
        ps.setString(2, "txn_scale_" + tenant + "_");
        ps.setString(3, source);
        ps.setString(4, destination);
        ps.setString(5, "ref_scale_");
        ps.setInt(6, ROWS);
        assertThat(ps.executeUpdate()).isEqualTo(ROWS);
      }
      c.commit();
    }
  }
}
