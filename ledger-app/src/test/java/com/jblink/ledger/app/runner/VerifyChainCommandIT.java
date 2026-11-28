package com.jblink.ledger.app.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.LedgerApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 09 §5, 03 §13: {@code --ledger.command=verify-chain [--tenant=<id>]} replays each tenant's chain
 * from genesis and exits 0 when intact, non-zero naming the tenant, {@code chain_seq} and {@code
 * transaction_id} of the first divergence.
 */
@ExtendWith(OutputCaptureExtension.class)
class VerifyChainCommandIT {

  @Test
  void exitsZeroForIntactChainsAndNonZeroAtTheFirstDivergence(CapturedOutput output)
      throws SQLException {
    String url = LedgerContainers.createMigratedDatabase("verify_chain_command_it");
    List<String> a = new ArrayList<>();
    List<String> b = new ArrayList<>();
    String tenantA;
    String tenantB;
    try (ConfigurableApplicationContext context =
        SpringApplication.run(LedgerApplication.class, args(url))) {
      tenantA = sealedTenant(context, 3, a);
      tenantB = sealedTenant(context, 2, b);
    }

    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class, args(url, "--ledger.command=verify-chain"))) {
      assertThat(SpringApplication.exit(context)).isZero();
    }
    assertThat(output.getOut())
        .contains("chain verified: tenant " + tenantA + ", 3 transactions sealed")
        .contains("chain verified: tenant " + tenantB + ", 2 transactions sealed");

    try (Connection c =
            DriverManager.getConnection(
                url, LedgerContainers.ADMIN_USER, LedgerContainers.ADMIN_PASSWORD);
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.transactions SET chain_hash = repeat('a', 64)"
                    + " WHERE transaction_id = ?")) {
      ps.setString(1, a.get(1));
      assertThat(ps.executeUpdate()).isOne();
    }

    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class, args(url, "--ledger.command=verify-chain"))) {
      assertThat(SpringApplication.exit(context)).isNotZero();
    }
    assertThat(output.getOut())
        .contains(
            "chain BROKEN: tenant " + tenantA + " at chain_seq 2 (transaction " + a.get(1) + ")");

    // --tenant=<id> verifies only that tenant.
    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class,
            args(url, "--ledger.command=verify-chain", "--tenant=" + tenantB))) {
      assertThat(SpringApplication.exit(context)).isZero();
    }
  }

  private static String sealedTenant(
      ConfigurableApplicationContext context, int rows, List<String> ids) {
    String tenant =
        context
            .getBean(TenantService.class)
            .create(NewTenant.named("cli", null))
            .tenant()
            .tenantId();
    TenantContext.callAs(
        tenant,
        () -> {
          String ledger =
              context
                  .getBean(LedgerService.class)
                  .create(new NewLedger("cli", Map.of()))
                  .ledgerId();
          String balance =
              context
                  .getBean(BalanceService.class)
                  .create(new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of()))
                  .balanceId();
          for (int i = 0; i < rows; i++) {
            ids.add(
                context
                    .getBean(TransactionService.class)
                    .record(
                        new NewTransaction(
                            BigDecimal.ONE,
                            null,
                            100,
                            "ref_" + UUID.randomUUID(),
                            "cli",
                            "USD",
                            "@World",
                            balance,
                            true,
                            BigDecimal.ZERO,
                            false,
                            false,
                            true,
                            null,
                            null,
                            null,
                            null,
                            Map.of()))
                    .transactionId());
          }
          assertThat(
                  context
                      .getBean(HashChainService.class)
                      .seal(Instant.parse("2999-01-01T00:00:00Z"), 1000))
              .isEqualTo(rows);
          return null;
        });
    return tenant;
  }

  private static String[] args(String url, String... extra) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--spring.main.web-application-type=none",
                "--spring.datasource.hikari.minimum-idle=1",
                "--spring.datasource.hikari.maximum-pool-size=4",
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=" + LedgerContainers.APP_USER,
                "--spring.datasource.password=" + LedgerContainers.APP_PASSWORD,
                "--ledger.datasource.admin.password=" + LedgerContainers.ADMIN_PASSWORD,
                "--ledger.tenancy.master-key-bcrypt-cost=4",
                "--spring.data.redis.url=" + LedgerContainers.redisUrl()));
    args.addAll(List.of(extra));
    return args.toArray(String[]::new);
  }
}
