package com.jblink.ledger.app.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.LedgerApplication;
import com.jblink.ledger.OwnDatabase;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.math.BigDecimal;
import java.sql.Connection;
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
 * 09 §5, 03 §13: {@code --ledger.command=verify-chain} replays the ledger's one hash chain from
 * genesis and exits 0 when it is intact, 2 at the first divergence, naming its {@code chain_seq}
 * and {@code transaction_id}.
 */
@ExtendWith(OutputCaptureExtension.class)
class VerifyChainCommandIT {

  static final String DATABASE = "app_verify_chain_command_it";

  @Test
  void exitsZeroForAnIntactChainAndTwoAtTheFirstDivergence(CapturedOutput output)
      throws SQLException {
    String url = OwnDatabase.url(DATABASE);
    List<String> ids = new ArrayList<>();
    try (ConfigurableApplicationContext context =
        SpringApplication.run(LedgerApplication.class, args(url))) {
      seal(context, 3, ids);
      seal(context, 2, ids);
    }

    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class, args(url, "--ledger.command=verify-chain"))) {
      assertThat(SpringApplication.exit(context)).isZero();
    }
    assertThat(output.getOut())
        .containsPattern("chain verified: 5 transactions sealed, head \\S+ at chain_seq 5");

    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.transactions SET chain_hash = repeat('a', 64)"
                    + " WHERE transaction_id = ?")) {
      ps.setString(1, ids.get(1));
      assertThat(ps.executeUpdate()).isOne();
    }

    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class, args(url, "--ledger.command=verify-chain"))) {
      assertThat(SpringApplication.exit(context)).isEqualTo(2);
    }
    assertThat(output.getOut())
        .contains("chain BROKEN at chain_seq 2 (transaction " + ids.get(1) + "): ");
  }

  /** Records {@code rows} transfers into a new balance and seals them into the chain. */
  private static void seal(ConfigurableApplicationContext context, int rows, List<String> ids) {
    String ledger =
        context
            .getBean(LedgerService.class)
            .create(new NewLedger("cli-" + UUID.randomUUID(), Map.of()))
            .ledgerId();
    String balance =
        context
            .getBean(BalanceService.class)
            .create(new NewBalance(ledger, "USD", 100L, null, Map.of()))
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
                "--spring.data.redis.url=" + LedgerContainers.redisUrl()));
    args.addAll(List.of(extra));
    return args.toArray(String[]::new);
  }
}
