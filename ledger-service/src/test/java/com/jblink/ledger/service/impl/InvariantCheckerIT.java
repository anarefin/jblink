package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ReversalService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.InvariantChecker;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Jledger 08: the reusable {@link InvariantChecker} passes on a tenant the service wrote, and
 * reports each kind of corruption when the stored rows are tampered with behind the triggers.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class InvariantCheckerIT {

  @Autowired TransactionService transactions;
  @Autowired InflightService inflight;
  @Autowired ReversalService reversals;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired HashChainService chain;

  String tenant;
  String world;
  String alice;
  String bob;
  String ledger;

  @BeforeEach
  void tenantWithActivity() {
    tenant = tenants.create(NewTenant.named("invariants", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    world = balance(ledger, null);
    alice = balance(ledger, null);
    bob = balance(ledger, null);
    as(() ->
        transactions.record(
            TransactionServiceIT.txn("100", world, alice).allowOverdraft().build()));
    as(() -> transactions.record(TransactionServiceIT.txn("30", alice, bob).build()));
    Transaction hold =
        as(() ->
            transactions.record(TransactionServiceIT.txn("20", alice, bob).inflight().build()));
    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(),
                InflightAction.COMMIT,
                null,
                BigInteger.valueOf(500),
                null,
                true)));
    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(), InflightAction.VOID, null, null, null, true)));
    Transaction open =
        as(() -> transactions.record(TransactionServiceIT.txn("7", bob, alice).inflight().build()));
    Transaction payout =
        as(() -> transactions.record(TransactionServiceIT.txn("10", alice, world).build()));
    as(() -> reversals.reverse(payout.transactionId()));
    assertThat(open.transactionId()).isNotBlank();
  }

  @Test
  void aTenantWrittenThroughTheServicesHoldsEveryInvariant() {
    assertThat(checker().violations()).isEmpty();
    checker().assertHolds();
  }

  // Ticket 14: a hot balance's amounts live in its shards; the checker reads the aggregate.
  @Test
  void aHotBalanceIsCheckedOnItsAggregateOverTheShards() throws SQLException {
    String hot = balance(ledger, 8);
    as(() -> transactions.record(TransactionServiceIT.txn("40", alice, hot).build()));
    as(() -> transactions.record(TransactionServiceIT.txn("15", hot, bob).build()));
    as(() -> transactions.record(TransactionServiceIT.txn("5", hot, bob).inflight().build()));

    assertThat(checker().violations()).isEmpty();

    tamper(
        "UPDATE ledger.balance_shards SET credit_balance = credit_balance + 3,"
            + " balance = balance + 3 WHERE balance_id = ? AND shard_no = 0",
        hot);
    assertThat(checker().violations())
        .anySatisfy(v -> assertThat(v).contains(hot).contains("credit_balance"));
  }

  @Test
  void aStoredBalanceThatNoLongerMatchesItsTransactionsIsReported() throws SQLException {
    tamper(
        "UPDATE ledger.balances SET credit_balance = credit_balance + 7, balance = balance + 7"
            + " WHERE balance_id = ?",
        alice);

    assertThat(checker().violations())
        .anySatisfy(v -> assertThat(v).contains("sum").contains("USD"))
        .anySatisfy(v -> assertThat(v).contains(alice).contains("credit_balance"));
    assertThatThrownBy(() -> checker().assertHolds()).isInstanceOf(AssertionError.class);
  }

  @Test
  void anInflightTotalThatNoLongerMatchesItsHoldsIsReported() throws SQLException {
    tamper(
        "UPDATE ledger.balances SET inflight_debit_balance = inflight_debit_balance + 1,"
            + " inflight_balance = inflight_balance - 1 WHERE balance_id = ?",
        bob);

    assertThat(checker().violations())
        .anySatisfy(v -> assertThat(v).contains(bob).contains("inflight_debit_balance"));
  }

  @Test
  void aBalanceBelowItsFloorIsReported() throws SQLException {
    tamper(
        "UPDATE ledger.balances SET debit_balance = debit_balance + 100000,"
            + " balance = balance - 100000 WHERE balance_id = ?",
        bob);

    assertThat(checker().violations())
        .anySatisfy(v -> assertThat(v).contains(bob).contains("floor"));
    // An unlimited balance has no floor.
    assertThat(checker().unlimited(bob).violations())
        .noneSatisfy(v -> assertThat(v).contains("floor"));
  }

  @Test
  void aBrokenHashChainIsReported() {
    assertThat(checker().chain(() -> Optional.of("seq 3 hash mismatch")).violations())
        .anySatisfy(v -> assertThat(v).contains("chain").contains("seq 3 hash mismatch"));
  }

  // Ticket 19: the load suite points the checker at the compose database, not the container.
  @Test
  void theCheckerReadsThroughTheConnectionItIsGiven() {
    int[] opened = {0};
    InvariantChecker given =
        checker()
            .connection(() -> {
              opened[0]++;
              return DriverManager.getConnection(
                  LedgerContainers.jdbcUrl(),
                  LedgerContainers.postgres().getUsername(),
                  LedgerContainers.postgres().getPassword());
            });

    assertThat(given.violations()).isEmpty();
    assertThat(opened[0]).isEqualTo(1);
  }

  private InvariantChecker checker() {
    return InvariantChecker.forTenant(tenant)
        .unlimited(world)
        .chain(() ->
            as(() -> {
              while (chain.seal(Instant.now().plusSeconds(1), 500) > 0) {
                // drain
              }
              var report = chain.verify();
              return report.verified()
                  ? Optional.<String>empty()
                  : Optional.of("seq " + report.brokenSeq() + " " + report.reason());
            }));
  }

  /** Writes behind the triggers (replica role), as corruption or a bug in a raw path would. */
  private void tamper(String sql, String balanceId) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection()) {
      try (Statement s = c.createStatement()) {
        s.execute("SET session_replication_role = replica");
      }
      try (PreparedStatement ps = c.prepareStatement(sql)) {
        ps.setString(1, balanceId);
        assertThat(ps.executeUpdate()).isEqualTo(1);
      }
    }
  }

  private String balance(String ledger, @Nullable Integer shardCount) {
    return as(
            () -> balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of(), shardCount)))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
