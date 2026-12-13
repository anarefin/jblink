package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.queue.support.OwnDatabase;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.EodService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerEventSequencer;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.EodRun;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.schedule.EodSchedule;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * The EOD job (jledger 17; 03 §12, 09 §5) on the worker profile: the cron is read in the business
 * timezone, the EOD snapshots are stamped with the closed business date, the integrity check is
 * stored in {@code eod_runs} and emitted to {@code ledger_events}, and of several nodes ticking
 * together one runs. A closed business date is never run again. The class has a database of its own
 * (business dates and the integrity check are ledger-wide); each test starts with no date closed.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true",
      "ledger.snapshots.tick=1h",
      "ledger.snapshots.batch-size=2",
      "ledger.business.timezone=Asia/Tokyo"
    })
@Import(EodJobIT.Config.class)
@DirtiesContext
class EodJobIT {

  static final String DATABASE = "eod_job_it";

  @TestConfiguration(proxyBeanMethods = false)
  static class Config {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }

    @Bean
    static DynamicPropertyRegistrar ownDatabase() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

  @Autowired BalanceSnapshotJob job;
  @Autowired LockProvider lockProvider;
  @Autowired EodService eod;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired HashChainService chain;
  @Autowired RedissonClient redisson;
  @Autowired Clock clock;
  @Autowired MeterRegistry meters;
  @Autowired LedgerEventSequencer sequencer;

  /** No business date closed yet: the EOD rows and events of earlier tests go (superuser). */
  @BeforeEach
  void noDateClosed() throws SQLException {
    redisson.getKeys().delete("ledger:lock:shedlock:" + BalanceSnapshotJob.LOCK_NAME);
    try (Connection c = OwnDatabase.superuser(DATABASE);
        var st = c.createStatement()) {
      st.execute("SET session_replication_role = replica");
      st.execute("DELETE FROM ledger.eod_runs");
      st.execute("DELETE FROM ledger.balance_snapshots");
      st.execute("DELETE FROM ledger.ledger_events");
      st.execute("DELETE FROM ledger.ledger_event_keys");
      st.execute("DELETE FROM ledger.ledger_event_inbox"); // events not yet sequenced (ADR 0006)
    }
  }

  // Just after Tokyo midnight the business day just ended is closed and passes.
  @Test
  void theDayIsClosedAtMidnightInTheBusinessTimezoneAndPasses() throws SQLException {
    Fixture t = fixture();
    LocalDate today = LocalDate.now(clock.withZone(TOKYO));
    Instant tokyoMidnight = today.plusDays(1).atStartOfDay(TOKYO).toInstant();

    // A minute before Tokyo midnight the last fire is before the ledger opened: nothing is due.
    assertThat(node(tokyoMidnight.minusSeconds(60), Duration.ZERO).run()).isZero();
    assertThat(eod.find(today)).isEmpty();
    double passedBefore = runs("passed");

    int written = node(tokyoMidnight.plusSeconds(30), Duration.ZERO).run();
    assertThat(written).isGreaterThanOrEqualTo(t.balances.size());

    EodRun run = eod.find(today).orElseThrow();
    assertThat(run.passed()).isTrue();
    assertThat(run.timezone()).isEqualTo("Asia/Tokyo");
    assertThat(run.businessDate()).isEqualTo(today);
    assertThat(run.snapshots())
        .isEqualTo(Integer.parseInt(strings("SELECT count(*) FROM ledger.balances").getFirst()));
    assertThat(run.details()).containsEntry("unbalanced_currencies", List.of());
    for (String b : t.balances) {
      assertThat(
              strings(
                  "SELECT CAST(business_date AS text) FROM ledger.balance_snapshots"
                      + " WHERE balance_id = ?",
                  b))
          .containsExactly(today.toString());
    }
    assertThat(events()).containsExactly("ledger.eod.completed," + today + ",true");
    // Jledger 18: the dashboards' EOD integrity panel and the EodIntegrityFailed alert.
    assertThat(runs("passed")).isEqualTo(passedBefore + 1);

    // A second tick the same night writes nothing and emits nothing.
    assertThat(node(tokyoMidnight.plusSeconds(90), Duration.ZERO).run()).isZero();
    assertThat(events()).hasSize(1);
  }

  // After an outage over several midnights, one tick closes every missed business date in order.
  @Test
  void anOutageOfSeveralDaysClosesEveryMissedDate() {
    fixture();
    LocalDate today = LocalDate.now(clock.withZone(TOKYO));

    node(EodSchedule.endOf(today.plusDays(2), TOKYO).plusSeconds(30), Duration.ZERO).run();

    for (LocalDate d : List.of(today, today.plusDays(1), today.plusDays(2))) {
      assertThat(eod.find(d)).isPresent();
    }
    assertThat(eod.lastClosed()).contains(today.plusDays(2));
  }

  // Forced failure: a tampered chain link and a balance that no posting explains. Both are put
  // back afterwards, so the other tests see a sound ledger.
  @Test
  void aTamperedLedgerFailsTheIntegrityCheck() throws SQLException {
    Fixture t = fixture();
    chain.seal(Instant.parse("2999-01-01T00:00:00Z"), 1000);
    String hash =
        strings(
                "SELECT chain_hash FROM ledger.transactions WHERE transaction_id = ?",
                t.transactionId)
            .getFirst();
    superuser(
        "UPDATE ledger.transactions SET chain_hash = repeat('b', 64) WHERE transaction_id = ?",
        t.transactionId);
    superuser(
        "UPDATE ledger.balances SET credit_balance = credit_balance + 7, balance = balance + 7"
            + " WHERE balance_id = ?",
        t.balances.getLast());
    try {
      LocalDate today = LocalDate.now(clock.withZone(TOKYO));
      Instant midnight = today.plusDays(1).atStartOfDay(TOKYO).toInstant();

      double failedBefore = runs("failed");

      node(midnight.plusSeconds(5), Duration.ZERO).run();

      EodRun run = eod.find(today).orElseThrow();
      assertThat(run.passed()).isFalse();
      assertThat(run.details()).containsEntry("unbalanced_currencies", List.of("USD"));
      assertThat(run.details().get("chain"))
          .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
          .containsEntry("verified", false)
          .containsEntry("broken_transaction_id", t.transactionId);
      assertThat(events()).containsExactly("ledger.eod.integrity_failed," + today + ",false");
      assertThat(runs("failed")).isEqualTo(failedBefore + 1);
      assertThat(
              strings(
                  "SELECT CAST(SUM(balance) AS text) FROM ledger.balance_snapshots"
                      + " WHERE business_date = CAST(? AS date)",
                  today.toString()))
          .containsExactly("7");
    } finally {
      // Put back past the append-only guards (a balance's credit never decreases otherwise).
      try (Connection c = OwnDatabase.superuser(DATABASE);
          var st = c.createStatement()) {
        st.execute("SET session_replication_role = replica");
        st.executeUpdate(
            "UPDATE ledger.transactions SET chain_hash = '"
                + hash
                + "' WHERE transaction_id = '"
                + t.transactionId
                + "'");
        st.executeUpdate(
            "UPDATE ledger.balances SET credit_balance = credit_balance - 7,"
                + " balance = balance - 7 WHERE balance_id = '"
                + t.balances.getLast()
                + "'");
      }
    }
  }

  // Several nodes tick at once: exactly one runs, and every balance gets one EOD snapshot.
  @Test
  void ofNodesTickingTogetherOneClosesTheDay() throws Exception {
    Fixture t = fixture();
    Instant at =
        LocalDate.now(clock.withZone(TOKYO))
            .plusDays(1)
            .atStartOfDay(TOKYO)
            .toInstant()
            .plusSeconds(1);
    List<BalanceSnapshotJob> nodes = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      nodes.add(node(at, Duration.ofMinutes(5)));
    }
    List<Future<Integer>> runs = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (BalanceSnapshotJob node : nodes) {
        runs.add(pool.submit(node::run));
      }
    }
    int ran = 0;
    for (Future<Integer> run : runs) {
      if (run.get() >= 0) {
        ran++;
      }
    }
    assertThat(ran).isOne();
    for (String b : t.balances) {
      assertThat(strings("SELECT id FROM ledger.balance_snapshots WHERE balance_id = ?", b))
          .hasSize(1);
    }
    assertThat(nodes.getFirst().run()).isEqualTo(-1);
  }

  @Test
  void aSnapshotCannotBeChangedOrDeleted() throws SQLException {
    Fixture t = fixture();
    node(
            LocalDate.now(clock.withZone(TOKYO)).plusDays(1).atStartOfDay(TOKYO).toInstant(),
            Duration.ZERO)
        .run();
    String b = t.balances.getFirst();
    for (String sql :
        List.of(
            "UPDATE ledger.balance_snapshots SET meta_data = '{\"k\":1}' WHERE balance_id = ?",
            "DELETE FROM ledger.balance_snapshots WHERE balance_id = ?")) {
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> superuser(sql, b))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("append-only");
    }
  }

  // The snapshot of business date D is as of the end of D in the business timezone: a posting
  // made after that cutoff but before the run is not in it, for an ordinary and a hot (sharded)
  // balance.
  @Test
  void aPostingAfterTheCutoffIsNotInThatDaysSnapshot() throws SQLException {
    LocalDate yesterday = LocalDate.now(clock.withZone(TOKYO)).minusDays(1);
    Instant cutoff = EodSchedule.endOf(yesterday, TOKYO);
    String ledger = ledgers.create(new NewLedger("eod", Map.of())).ledgerId();
    String plain = balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
    String hot =
        balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of(), 8)).balanceId();
    String before = transfer("@World", plain, "100");
    transfer(plain, hot, "40");
    String world =
        strings(
                "SELECT balance_id FROM ledger.balances WHERE indicator = ? AND currency = 'USD'",
                "@World")
            .getFirst();
    // Before the cutoff: the balances and the first posting. The second is after it, as is every
    // other balance and posting of this database.
    for (String b : List.of(plain, hot, world)) {
      backdate("UPDATE ledger.balances SET created_at = ? WHERE balance_id = ?", cutoff, b);
    }
    backdate(
        "UPDATE ledger.transactions SET created_at = ? WHERE transaction_id = ?", cutoff, before);

    EodRun run = eod.close(yesterday, 2).run();

    assertThat(run.passed()).isTrue();
    assertThat(snapshot(plain, yesterday)).isEqualTo("10000,10000,0");
    assertThat(snapshot(hot, yesterday)).isEqualTo("0,0,0");
    assertThat(snapshot(world, yesterday)).startsWith("-10000,");
    assertThat(
            strings(
                "SELECT last_tx_id FROM ledger.balance_snapshots WHERE balance_id = ?"
                    + " AND business_date = CAST(? AS date)",
                plain,
                yesterday.toString()))
        .containsExactly(before);
  }

  private static String snapshot(String balanceId, LocalDate date) {
    return strings(
            "SELECT CAST(balance AS text) || ',' || CAST(credit_balance AS text) || ','"
                + " || CAST(debit_balance AS text) FROM ledger.balance_snapshots"
                + " WHERE balance_id = ? AND business_date = CAST(? AS date)",
            balanceId,
            date.toString())
        .getFirst();
  }

  /** Moves rows to one hour before {@code cutoff}, past the append-only guards (superuser). */
  private static void backdate(String sql, Instant cutoff, String param) throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE)) {
      try (var st = c.createStatement()) {
        st.execute("SET session_replication_role = replica");
      }
      try (PreparedStatement ps = c.prepareStatement(sql)) {
        ps.setObject(
            1, java.time.OffsetDateTime.ofInstant(cutoff.minusSeconds(3600), ZoneOffset.UTC));
        ps.setString(2, param);
        ps.executeUpdate();
      }
    }
  }

  /** Two balances of a new ledger, funded from {@code @World} and then moved between. */
  record Fixture(List<String> balances, String transactionId) {}

  private Fixture fixture() {
    String ledger = ledgers.create(new NewLedger("eod", Map.of())).ledgerId();
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      ids.add(balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId());
    }
    String txn = transfer("@World", ids.get(0), "100");
    transfer(ids.get(0), ids.get(1), "40");
    return new Fixture(ids, txn);
  }

  private String transfer(String source, String destination, String amount) {
    return transactions
        .record(
            new NewTransaction(
                new BigDecimal(amount),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "eod",
                "USD",
                source,
                destination,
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
        .transactionId();
  }

  private BalanceSnapshotJob node(Instant now, Duration lockAtLeastFor) {
    return new BalanceSnapshotJob(
        new DefaultLockingTaskExecutor(lockProvider),
        eod,
        BusinessTimezone.of(TOKYO.getId()),
        () ->
            ledgers
                .get(com.jblink.ledger.persistence.repository.LedgerRepository.GENERAL_LEDGER_ID)
                .createdAt(),
        EodSchedule.of("0 0 0 * * *"),
        2,
        Duration.ofHours(1),
        lockAtLeastFor,
        Clock.fixed(now, ZoneOffset.UTC));
  }

  /** {@code ledger.eod.runs{outcome}}: registered at start-up, so it is there before any run. */
  private double runs(String outcome) {
    return meters.get("ledger.eod.runs").tag("outcome", outcome).counters().stream()
        .mapToDouble(io.micrometer.core.instrument.Counter::count)
        .sum();
  }

  private List<String> events() {
    sequencer.drain(); // events get their seqs after commit (ADR 0006)
    return strings(
        "SELECT type || ',' || (payload->>'business_date') || ',' || (payload->>'passed')"
            + " FROM ledger.ledger_events WHERE type LIKE 'ledger.eod.%' ORDER BY seq");
  }

  private static List<String> strings(String sql, String... params) {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) {
        ps.setString(i + 1, params[i]);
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

  private static void superuser(String sql, String param) throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, param);
      ps.executeUpdate();
    }
  }
}
