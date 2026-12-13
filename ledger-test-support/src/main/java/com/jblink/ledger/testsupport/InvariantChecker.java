package com.jblink.ledger.testsupport;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The ledger's core invariants (jledger 08, spec Phase 2 items 4 and 5), read from the shared
 * {@link LedgerContainers} database as the superuser, or through {@link #connection}. By default
 * the whole ledger is checked; {@link #onlyBalances} narrows it to a closed set of balances (the
 * balances one test created, among which all of its money moves):
 *
 * <ol>
 *   <li>Σ {@code balance} and Σ {@code inflight_balance} per currency are 0 (money is only moved,
 *       never created). Valid for same-currency postings, which is all a test makes.
 *   <li>No balance's available amount ({@code balance - inflight_debit_balance}) is below its
 *       floor: 0 unless declared with {@link #floor} or {@link #unlimited}.
 *   <li>Each stored balance equals a recomputation from its transactions: credit and debit from the
 *       APPLIED rows; inflight credit and debit from the INFLIGHT rows minus their APPLIED (commit)
 *       and VOID children.
 *   <li>The hash chain verifies, through the check given to {@link #chain} (the chain service lives
 *       above this module).
 *   <li>With {@link #eventFeed}: the event feed's seqs are exactly 1..max, each once, and every
 *       event has its key row with the same seq (ADR 0006: seqs are given after commit, still
 *       gap-free). Off by default, since some tests write or delete events directly.
 * </ol>
 *
 * <p>Run it once the system has settled (queues drained, nothing in flight).
 */
public final class InvariantChecker {

  private final Map<String, BigInteger> floors = new HashMap<>();
  private final Set<String> unlimited = new HashSet<>();
  private @Nullable Supplier<Optional<String>> chain;
  private ConnectionSource connections = LedgerContainers::superuserConnection;
  private @Nullable Set<String> scope;
  private boolean eventFeed;

  private InvariantChecker() {}

  /** Checks every balance and transaction of the ledger. */
  public static InvariantChecker forLedger() {
    return new InvariantChecker();
  }

  /**
   * Checks only {@code balanceIds} and the transactions that touch them. The sum invariant holds
   * only if the set is closed: every posting to one of them has its other side in the set too.
   */
  public InvariantChecker onlyBalances(Collection<String> balanceIds) {
    this.scope = Set.copyOf(balanceIds);
    return this;
  }

  /** The lowest available amount {@code balanceId} may reach, in minor units (e.g. -500). */
  public InvariantChecker floor(String balanceId, BigInteger floor) {
    floors.put(balanceId, floor);
    unlimited.remove(balanceId);
    return this;
  }

  /** {@code balanceId} has no floor (a funding balance posted with allow_overdraft). */
  public InvariantChecker unlimited(String balanceId) {
    unlimited.add(balanceId);
    floors.remove(balanceId);
    return this;
  }

  /** Runs {@code check} as the chain invariant: empty when the chain verifies, else the reason. */
  public InvariantChecker chain(Supplier<Optional<String>> check) {
    this.chain = check;
    return this;
  }

  /** Also checks that the event feed's seqs are gap-free and match their keys (ADR 0006). */
  public InvariantChecker eventFeed() {
    this.eventFeed = true;
    return this;
  }

  /**
   * Reads the ledger through {@code source} instead of the shared test container, e.g. the compose
   * database for the load suite (jledger 19).
   */
  public InvariantChecker connection(ConnectionSource source) {
    this.connections = source;
    return this;
  }

  /** Opens a JDBC connection; may throw {@link SQLException}. */
  @FunctionalInterface
  public interface ConnectionSource {
    Connection open() throws SQLException;
  }

  /** Throws an {@link AssertionError} listing every violation, if any. */
  public void assertHolds() {
    List<String> violations = violations();
    if (!violations.isEmpty()) {
      throw new AssertionError("ledger invariants violated:\n  " + String.join("\n  ", violations));
    }
  }

  /** Every violated invariant, one line each; empty when all hold. */
  public List<String> violations() {
    List<Row> balances;
    List<Txn> txns;
    List<String> events = List.of();
    try (Connection c = connections.open()) {
      c.setAutoCommit(false);
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      balances = balances(c);
      txns = transactions(c);
      if (eventFeed) {
        events = events(c);
      }
      c.commit();
    } catch (SQLException e) {
      throw new IllegalStateException("could not read the ledger", e);
    }
    List<String> violations = new ArrayList<>();
    sums(balances, violations);
    floors(balances, violations);
    recomputation(balances, txns, violations);
    violations.addAll(events);
    if (chain != null) {
      chain.get().ifPresent(reason -> violations.add("hash chain does not verify: " + reason));
    }
    return violations;
  }

  private static void sums(List<Row> balances, List<String> violations) {
    Map<String, BigInteger[]> perCurrency = new TreeMap<>();
    for (Row b : balances) {
      BigInteger[] s =
          perCurrency.computeIfAbsent(
              b.currency, k -> new BigInteger[] {BigInteger.ZERO, BigInteger.ZERO});
      s[0] = s[0].add(b.balance);
      s[1] = s[1].add(b.inflightCredit.subtract(b.inflightDebit));
    }
    perCurrency.forEach((currency, s) -> {
      if (s[0].signum() != 0) {
        violations.add("sum of balance in " + currency + " is " + s[0] + ", not 0");
      }
      if (s[1].signum() != 0) {
        violations.add("sum of inflight_balance in " + currency + " is " + s[1] + ", not 0");
      }
    });
  }

  private void floors(List<Row> balances, List<String> violations) {
    for (Row b : balances) {
      if (unlimited.contains(b.id)) {
        continue;
      }
      BigInteger floor = floors.getOrDefault(b.id, BigInteger.ZERO);
      BigInteger available = b.balance.subtract(b.inflightDebit);
      if (available.compareTo(floor) < 0) {
        violations.add(
            "balance %s available %s is below its floor %s".formatted(b.id, available, floor));
      }
    }
  }

  private static void recomputation(List<Row> balances, List<Txn> txns, List<String> violations) {
    Set<String> inflightRows = new HashSet<>();
    for (Txn t : txns) {
      if (t.status.equals("INFLIGHT")) {
        inflightRows.add(t.id);
      }
    }
    Map<String, Recomputed> byBalance = new HashMap<>();
    for (Txn t : txns) {
      boolean settles = t.parent != null && inflightRows.contains(t.parent);
      switch (t.status) {
        case "APPLIED" -> {
          side(byBalance, t.source).debit = side(byBalance, t.source).debit.add(t.amount);
          side(byBalance, t.destination).credit =
              side(byBalance, t.destination).credit.add(t.amount);
          if (settles) {
            release(byBalance, t);
          }
        }
        case "INFLIGHT" -> {
          Recomputed src = side(byBalance, t.source);
          src.inflightDebit = src.inflightDebit.add(t.amount);
          Recomputed dst = side(byBalance, t.destination);
          dst.inflightCredit = dst.inflightCredit.add(t.amount);
        }
        case "VOID" -> {
          if (settles) {
            release(byBalance, t);
          }
        }
        default -> {
          // QUEUED, SCHEDULED and REJECTED rows move no money.
        }
      }
    }
    for (Row b : balances) {
      Recomputed r = byBalance.getOrDefault(b.id, new Recomputed());
      compare(violations, b.id, "credit_balance", b.credit, r.credit);
      compare(violations, b.id, "debit_balance", b.debit, r.debit);
      compare(violations, b.id, "inflight_credit_balance", b.inflightCredit, r.inflightCredit);
      compare(violations, b.id, "inflight_debit_balance", b.inflightDebit, r.inflightDebit);
    }
  }

  private static void release(Map<String, Recomputed> byBalance, Txn t) {
    Recomputed src = side(byBalance, t.source);
    src.inflightDebit = src.inflightDebit.subtract(t.amount);
    Recomputed dst = side(byBalance, t.destination);
    dst.inflightCredit = dst.inflightCredit.subtract(t.amount);
  }

  private static Recomputed side(Map<String, Recomputed> byBalance, String balanceId) {
    return byBalance.computeIfAbsent(balanceId, k -> new Recomputed());
  }

  private static void compare(
      List<String> violations, String id, String column, BigInteger stored, BigInteger recomputed) {
    if (stored.compareTo(recomputed) != 0) {
      violations.add(
          "balance %s %s is %s but its transactions give %s"
              .formatted(id, column, stored, recomputed));
    }
  }

  /** The event feed's violations: seqs not exactly 1..max, or events without a matching key. */
  private static List<String> events(Connection c) throws SQLException {
    List<String> out = new ArrayList<>();
    try (PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*), count(DISTINCT seq), coalesce(max(seq), 0)"
                    + " FROM ledger.ledger_events");
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      long rows = rs.getLong(1);
      long distinct = rs.getLong(2);
      long max = rs.getLong(3);
      if (rows != distinct) {
        out.add("event feed: " + (rows - distinct) + " seqs are used more than once");
      }
      if (distinct != max) {
        out.add("event feed: seqs 1.." + max + " have " + (max - distinct) + " gaps");
      }
    }
    try (PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.ledger_events e WHERE NOT EXISTS (SELECT 1"
                    + " FROM ledger.ledger_event_keys k WHERE k.seq = e.seq)");
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      if (rs.getLong(1) > 0) {
        out.add("event feed: " + rs.getLong(1) + " events have no key row with their seq");
      }
    }
    return out;
  }

  /** Each balance's aggregate: its own row plus, for a hot balance, its shards (ticket 14). */
  private List<Row> balances(Connection c) throws SQLException {
    List<Row> rows = new ArrayList<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT b.balance_id, b.currency,"
                + " b.balance + COALESCE(s.balance, 0),"
                + " b.credit_balance + COALESCE(s.credit_balance, 0),"
                + " b.debit_balance + COALESCE(s.debit_balance, 0),"
                + " b.inflight_credit_balance + COALESCE(s.inflight_credit_balance, 0),"
                + " b.inflight_debit_balance + COALESCE(s.inflight_debit_balance, 0)"
                + " FROM ledger.balances b LEFT JOIN ("
                + "   SELECT balance_id, sum(balance) AS balance,"
                + "     sum(credit_balance) AS credit_balance, sum(debit_balance) AS debit_balance,"
                + "     sum(inflight_credit_balance) AS inflight_credit_balance,"
                + "     sum(inflight_debit_balance) AS inflight_debit_balance"
                + "   FROM ledger.balance_shards GROUP BY balance_id"
                + " ) s ON s.balance_id = b.balance_id")) {
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          if (!inScope(rs.getString(1))) {
            continue;
          }
          rows.add(
              new Row(
                  rs.getString(1),
                  rs.getString(2),
                  integer(rs, 3),
                  integer(rs, 4),
                  integer(rs, 5),
                  integer(rs, 6),
                  integer(rs, 7)));
        }
      }
    }
    return rows;
  }

  private List<Txn> transactions(Connection c) throws SQLException {
    List<Txn> rows = new ArrayList<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT transaction_id, parent_transaction, source, destination, precise_amount, status"
                + " FROM ledger.transactions WHERE source IS NOT NULL"
                + " AND destination IS NOT NULL ORDER BY id")) {
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          if (!inScope(rs.getString(3)) && !inScope(rs.getString(4))) {
            continue;
          }
          rows.add(
              new Txn(
                  rs.getString(1),
                  rs.getString(2),
                  rs.getString(3),
                  rs.getString(4),
                  integer(rs, 5),
                  rs.getString(6)));
        }
      }
    }
    return rows;
  }

  private boolean inScope(@Nullable String balanceId) {
    return scope == null || (balanceId != null && scope.contains(balanceId));
  }

  private static BigInteger integer(ResultSet rs, int column) throws SQLException {
    return rs.getBigDecimal(column).toBigIntegerExact();
  }

  private record Row(
      String id,
      String currency,
      BigInteger balance,
      BigInteger credit,
      BigInteger debit,
      BigInteger inflightCredit,
      BigInteger inflightDebit) {}

  private record Txn(
      String id,
      @Nullable String parent,
      String source,
      String destination,
      BigInteger amount,
      String status) {}

  private static final class Recomputed {
    BigInteger credit = BigInteger.ZERO;
    BigInteger debit = BigInteger.ZERO;
    BigInteger inflightCredit = BigInteger.ZERO;
    BigInteger inflightDebit = BigInteger.ZERO;
  }
}
