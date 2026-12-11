package com.jblink.ledger.queue.invariants;

import static org.awaitility.Awaitility.await;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BulkTransactionService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ReversalService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.InvariantChecker;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;

/**
 * One ledger for the jledger 08 invariant and chaos suites: a funding balance {@code world} (posts
 * with allow_overdraft, so it is unlimited) and {@code accounts} funded from it, each with floor 0.
 * Every operation goes through the public services, as the API would call them.
 */
final class LedgerScenario {

  static final String CURRENCY = "USD";
  static final long PRECISION = 100;

  /** The balances of the scenario's ledger; its parameter is the ledger id. */
  private static final String OWN_BALANCES =
      "(SELECT balance_id FROM ledger.balances WHERE ledger_id = ?)";

  final String ledger;
  final String world;
  final List<String> accounts = new ArrayList<>();

  /** Every balance of this scenario: the closed set its money moves within. */
  private final List<String> owned = new java.util.concurrent.CopyOnWriteArrayList<>();

  private final TransactionService transactions;
  private final BulkTransactionService bulk;
  private final InflightService inflight;
  private final ReversalService reversals;
  private final BalanceService balances;
  private final HashChainService chain;

  LedgerScenario(ApplicationContext ctx, String name, int accountCount, long fundingEach) {
    this.transactions = ctx.getBean(TransactionService.class);
    this.bulk = ctx.getBean(BulkTransactionService.class);
    this.inflight = ctx.getBean(InflightService.class);
    this.reversals = ctx.getBean(ReversalService.class);
    this.balances = ctx.getBean(BalanceService.class);
    this.chain = ctx.getBean(HashChainService.class);
    this.ledger =
        as(() -> ctx.getBean(LedgerService.class).create(new NewLedger("ops", Map.of())))
            .ledgerId();
    this.world = balance();
    for (int i = 0; i < accountCount; i++) {
      String account = balance();
      accounts.add(account);
      if (fundingEach > 0) {
        sync(world, account, fundingEach, true);
      }
    }
  }

  String balance() {
    String id =
        as(() -> balances.create(new NewBalance(ledger, CURRENCY, PRECISION, null, Map.of(), null)))
            .balanceId();
    owned.add(id);
    return id;
  }

  Transaction sync(String from, String to, long minor, boolean allowOverdraft) {
    return as(() -> transactions.record(txn(from, to, minor, allowOverdraft, true, false)));
  }

  Transaction queued(String from, String to, long minor) {
    return as(() -> transactions.record(txn(from, to, minor, false, false, false)));
  }

  Transaction record(NewTransaction request) {
    return as(() -> transactions.record(request));
  }

  Transaction hold(String from, String to, long minor) {
    return as(() -> transactions.record(txn(from, to, minor, false, true, true)));
  }

  Transaction settle(
      String holdId, InflightAction action, @Nullable Long minor, @Nullable String reference) {
    return as(() ->
            inflight.act(
                new InflightActionRequest(
                    holdId,
                    action,
                    null,
                    minor == null ? null : BigInteger.valueOf(minor),
                    reference,
                    true)))
        .transaction();
  }

  String bulk(List<long[]> legs, boolean atomic) {
    List<NewTransaction> items = new ArrayList<>();
    for (long[] leg : legs) {
      items.add(
          txn(accounts.get((int) leg[0]), accounts.get((int) leg[1]), leg[2], false, true, false));
    }
    return as(() -> bulk.submit(new NewBulkTransaction(items, false, atomic, false, true)))
        .status();
  }

  Transaction reverse(String transactionId) {
    return as(() -> reversals.reverse(transactionId));
  }

  static NewTransaction txn(
      String from, String to, long minor, boolean allowOverdraft, boolean skipQueue, boolean held) {
    return new NewTransaction(
        null,
        BigInteger.valueOf(minor),
        PRECISION,
        "ref_" + UUID.randomUUID(),
        "invariants",
        CURRENCY,
        from,
        to,
        allowOverdraft,
        java.math.BigDecimal.ZERO,
        held,
        false,
        skipQueue,
        null,
        null,
        null,
        null,
        Map.of());
  }

  /** Waits until every QUEUED parent has its queue copy (applied or rejected). */
  void awaitQueuesDrained(Duration atMost) {
    await()
        .atMost(atMost)
        .pollInterval(Duration.ofMillis(100))
        .until(() -> unsettledQueuedParents() == 0);
  }

  long unsettledQueuedParents() {
    return longQuery(
        "SELECT count(*) FROM ledger.transactions p WHERE p.source IN "
            + OWN_BALANCES
            + " AND p.status = 'QUEUED'"
            + " AND NOT EXISTS (SELECT 1 FROM ledger.transactions c"
            + " WHERE c.parent_transaction = p.transaction_id)");
  }

  /** The copies written for {@code parentId} (a queue copy each time a task was applied). */
  long copiesOf(String parentId) {
    return longQuery(
        "SELECT count(*) FROM ledger.transactions WHERE parent_transaction = '"
            + parentId.replace("'", "")
            + "'");
  }

  /** The queue copy of {@code parentId}. */
  String copyOf(String parentId) {
    return strings(
            "SELECT transaction_id FROM ledger.transactions WHERE parent_transaction = '"
                + parentId.replace("'", "")
                + "'")
        .getFirst();
  }

  /** Everything money-relevant the scenario has: balances and transaction rows. */
  List<String> state() {
    List<String> rows = new ArrayList<>();
    rows.addAll(
        strings(
            "SELECT balance_id || ':' || balance || ':' || credit_balance || ':' || debit_balance"
                + " || ':' || inflight_credit_balance || ':' || inflight_debit_balance"
                + " FROM ledger.balances WHERE ledger_id = ? ORDER BY balance_id"));
    rows.addAll(
        strings(
            "SELECT transaction_id || ':' || reference || ':' || status || ':' || precise_amount"
                + " FROM ledger.transactions WHERE source IN "
                + OWN_BALANCES
                + " OR destination IN "
                + OWN_BALANCES
                + " ORDER BY id"));
    return rows;
  }

  InvariantChecker checker() {
    return InvariantChecker.forLedger()
        .onlyBalances(owned)
        .unlimited(world)
        .chain(this::verifyChain);
  }

  private Optional<String> verifyChain() {
    return as(() -> {
      while (chain.seal(Instant.now().plus(Duration.ofDays(1)), 1000) > 0) {
        // seal everything written so far
      }
      ChainReport report = chain.verify();
      return report.verified()
          ? Optional.<String>empty()
          : Optional.of("seq " + report.brokenSeq() + ": " + report.reason());
    });
  }

  <T> T as(Supplier<T> work) {
    return work.get();
  }

  private long longQuery(String sql) {
    return Long.parseLong(strings(sql).getFirst());
  }

  private List<String> strings(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      int params = (int) sql.chars().filter(ch -> ch == '?').count();
      for (int i = 1; i <= params; i++) {
        ps.setString(i, ledger);
      }
      List<String> out = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(rs.getString(1));
        }
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
