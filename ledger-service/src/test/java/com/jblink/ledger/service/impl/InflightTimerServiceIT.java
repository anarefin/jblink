package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.InProcessInflightActionQueue;
import com.jblink.ledger.service.InProcessInflightTimerScheduler;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.InflightTimerRecovery;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Inflight auto-expiry and auto-commit against PostgreSQL (03 §7 IF-11, 04 §5; ticket 21): the
 * timers a hold records in its own transaction, what a fired timer does, and its races with manual
 * actions. Ports Jblink {@code TestProcessInflightCommitAndExpiry}, {@code
 * TestProcessInflightExpiry_CommittedQueuedHoldLeavesOtherHold} and the expiry scenarios of {@code
 * queue_enqueue_test.go} at the service seam. Every hold is 100.00 at precision 100 (10000).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, InflightTimerServiceIT.Meters.class})
class InflightTimerServiceIT {

  static final Instant LATER =
      Instant.now().plus(Duration.ofDays(1)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

  @Autowired InflightService inflight;
  @Autowired InflightTimerRecovery recovery;
  @Autowired TransactionService transactions;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired InProcessInflightActionQueue queue;
  @Autowired InProcessInflightTimerScheduler scheduler;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  String tenant;
  String src;
  String dst;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("timers", null)).tenant().tenantId();
    String ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance(ledger);
    dst = balance(ledger);
  }

  // IF-11, 04 §5: a hold with both dates records one timer event per date, in its own
  // transaction, keyed by the task ids <txnId>:expiry and <txnId>.
  @Test
  void aHoldWithDatesRecordsItsTimersWithTheRow() {
    Instant expiry = LATER;
    Instant commit = LATER.plusSeconds(60);
    Transaction hold =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("100", src, dst)
                    .allowOverdraft()
                    .inflight()
                    .expiresAt(expiry)
                    .commitsAt(commit)
                    .build()));

    assertThat(timerEvents(hold.transactionId()))
        .containsExactlyInAnyOrder(
            hold.transactionId() + ":expiry|void|" + expiry,
            hold.transactionId() + "|commit|" + commit);
  }

  @Test
  void aHoldWithoutDatesOrANonInflightRowRecordsNoTimer() {
    Transaction hold = hold(null, null);
    Transaction plain =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("1", src, dst).allowOverdraft().expiresAt(LATER).build()));

    assertThat(timerEvents(hold.transactionId())).isEmpty();
    assertThat(timerEvents(plain.transactionId())).isEmpty();
  }

  // TestProcessInflightCommitAndExpiry (expiry half): the remainder is voided as a manual void
  // does, with its event, and counted.
  @Test
  void anExpiryVoidsTheHold() {
    double voids = count(InflightServiceImpl.VOID_METRIC);
    Transaction hold = hold(LATER, null);

    TaskOutcome outcome = fire(hold.transactionId(), InflightAction.VOID);

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    Transaction child = Objects.requireNonNull(outcome.queueCopy());
    assertThat(child.status()).isEqualTo(TransactionStatus.VOID);
    assertThat(child.reference()).isEqualTo(hold.transactionId() + "_void_timer");
    assertThat(child.preciseAmount()).isEqualTo(BigInteger.valueOf(10_000));
    assertBalances(0, 0, 0, 0);
    assertThat(outbox(child.transactionId()))
        .containsExactlyInAnyOrder("EVENT:transaction.void", "MONITOR_EVAL", "MONITOR_EVAL");
    assertThat(count(InflightServiceImpl.VOID_METRIC)).isEqualTo(voids + 1);
    assertThat(count(InflightServiceImpl.TIMER_METRIC, "result", "applied")).isGreaterThan(0);
  }

  // TestProcessInflightCommitAndExpiry (commit half): the full remainder is committed.
  @Test
  void anAutoCommitCommitsTheRemainder() {
    double commits = count(InflightServiceImpl.COMMIT_METRIC);
    Transaction hold = hold(null, LATER);

    TaskOutcome outcome = fire(hold.transactionId(), InflightAction.COMMIT);

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(Objects.requireNonNull(outcome.queueCopy()).status())
        .isEqualTo(TransactionStatus.APPLIED);
    assertBalances(-10_000, 0, 10_000, 0);
    assertThat(count(InflightServiceImpl.COMMIT_METRIC)).isEqualTo(commits + 1);
  }

  // IF-2, IF-4: partially committed before expiry, only the remainder is voided, and the
  // children add up to the hold.
  @Test
  void anExpiryAfterAPartialCommitVoidsOnlyTheRemainder() {
    Transaction hold = hold(LATER, null);
    now(hold.transactionId(), InflightAction.COMMIT, 3000L);

    Transaction voided =
        Objects.requireNonNull(fire(hold.transactionId(), InflightAction.VOID).queueCopy());

    assertThat(voided.preciseAmount()).isEqualTo(BigInteger.valueOf(7000));
    assertBalances(-3000, 0, 3000, 0);
    assertThat(sumOfChildren(hold.transactionId())).isEqualTo("10000");
    assertThat(children(hold.transactionId())).containsExactly("APPLIED", "VOID");
  }

  // IF-11, 04 §3.4: a timer on a hold already settled is acknowledged, changes nothing, and is
  // counted.
  @Test
  void aTimerOnASettledHoldIsAcknowledgedWithoutEffect() {
    Transaction committed = hold(LATER, null);
    now(committed.transactionId(), InflightAction.COMMIT, null);
    Transaction voided = hold(null, LATER);
    now(voided.transactionId(), InflightAction.VOID, null);
    Transaction plain =
        as(() ->
            transactions.record(TransactionServiceIT.txn("1", src, dst).allowOverdraft().build()));
    double skipped = count(InflightServiceImpl.TIMER_METRIC, "result", "already_processed");

    assertThat(fire(committed.transactionId(), InflightAction.VOID).kind())
        .isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(fire(voided.transactionId(), InflightAction.COMMIT).kind())
        .isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(fire(plain.transactionId(), InflightAction.VOID).kind())
        .isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(fire("txn_" + UUID.randomUUID(), InflightAction.VOID).kind())
        .isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);

    assertBalances(-10_100, 0, 10_100, 0);
    assertThat(children(committed.transactionId())).containsExactly("APPLIED");
    assertThat(children(voided.transactionId())).containsExactly("VOID");
    assertThat(count(InflightServiceImpl.TIMER_METRIC, "result", "already_processed"))
        .isEqualTo(skipped + 4);
  }

  // CG-2: a timer redelivered after its child was written is a no-op.
  @Test
  void aRedeliveredTimerAppliesOnce() {
    Transaction hold = hold(LATER, null);

    assertThat(fire(hold.transactionId(), InflightAction.VOID).kind())
        .isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(fire(hold.transactionId(), InflightAction.VOID).kind())
        .isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);

    assertThat(children(hold.transactionId())).containsExactly("VOID");
    assertBalances(0, 0, 0, 0);
  }

  // A queued hold gets its timers when the worker writes its INFLIGHT copy, keyed by the copy.
  // TestProcessInflightExpiry_CommittedQueuedHoldLeavesOtherHold: expiring one hold leaves another.
  @Test
  void aQueuedHoldsTimerTargetsItsQueueCopyAndLeavesOtherHolds() {
    Transaction other = hold(null, null);
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("100", src, dst)
                    .allowOverdraft()
                    .inflight()
                    .skipQueue(false)
                    .expiresAt(LATER)
                    .build()));
    assertThat(timerEvents(parent.transactionId())).isEmpty();
    String copyId = "txn_" + UUID.randomUUID();
    processor.process(
        new TransactionTask(tenant, copyId, parent.transactionId(), Instant.now(), 0, null));
    assertThat(timerEvents(copyId)).containsExactly(copyId + ":expiry|void|" + LATER);

    assertThat(fire(copyId, InflightAction.VOID).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(children(copyId)).containsExactly("VOID");
    assertThat(children(other.transactionId())).isEmpty();
    assertBalances(0, -10_000, 0, 10_000);
  }

  // 04 §2, IF-8: a timer and a manual void race on one hold; exactly one VOID is written and the
  // loser sees the normal outcome.
  @Test
  void aTimerAndAManualVoidRacingApplyOnce() throws Exception {
    List<Transaction> holds = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      holds.add(hold(LATER, null));
    }
    List<Future<?>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (Transaction h : holds) {
        results.add(pool.submit(() -> fireUntilAcknowledged(h.transactionId())));
        results.add(pool.submit(() -> manualVoid(h.transactionId())));
      }
    }
    for (Future<?> f : results) {
      f.get();
    }
    for (Transaction h : holds) {
      assertThat(children(h.transactionId())).containsExactly("VOID");
    }
    assertBalances(0, 0, 0, 0);
  }

  // The pending marker: while a manual queued action is pending the timer steps back (left for
  // redelivery), so the action accepted first applies first and the timer then voids what is left.
  @Test
  void aTimerWaitsForAPendingQueuedAction() {
    Transaction hold = hold(LATER, null);
    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(),
                InflightAction.COMMIT,
                null,
                BigInteger.valueOf(4000),
                null,
                false)));

    TaskOutcome deferred = fire(hold.transactionId(), InflightAction.VOID);
    assertThat(deferred.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(children(hold.transactionId())).isEmpty();

    assertThat(inflight.runQueued(queue.take(tenant).getFirst()).kind())
        .isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(fire(hold.transactionId(), InflightAction.VOID).kind())
        .isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(children(hold.transactionId())).containsExactly("APPLIED", "VOID");
    assertBalances(-4000, 0, 4000, 0);
  }

  // 07 §2: a timer runs under its own tenant; another tenant's hold is invisible to it.
  @Test
  void aTimerOnlyTouchesItsOwnTenant() {
    Transaction hold = hold(LATER, null);
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    TaskOutcome outcome =
        inflight.runTimer(
            new InflightTimer(other, hold.transactionId(), InflightAction.VOID, Instant.now()));

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(children(hold.transactionId())).isEmpty();
    assertBalances(0, -10_000, 0, 10_000);
  }

  // 04 §5 hook for the sweeper (ticket 17): overdue timers without a resolving child are found in
  // Postgres and handed back to the scheduler.
  @Test
  void overdueTimersWithoutAResolvingChildAreRequeued() {
    Instant past = Instant.now().minus(Duration.ofMinutes(10));
    Transaction overdue = hold(past, null);
    Transaction overdueCommit = hold(null, past);
    Transaction notYet = hold(LATER, null);
    Transaction resolved = hold(past, null);
    now(resolved.transactionId(), InflightAction.VOID, null);

    List<InflightTimer> found = as(() -> recovery.overdue(Instant.now().minusSeconds(60), 100));

    assertThat(found)
        .extracting(InflightTimer::taskId)
        .containsExactlyInAnyOrder(
            overdue.transactionId() + ":expiry", overdueCommit.transactionId());
    assertThat(found).allSatisfy(t -> assertThat(t.tenantId()).isEqualTo(tenant));
    assertThat(found).noneMatch(t -> t.transactionId().equals(notYet.transactionId()));

    int requeued = as(() -> recovery.requeueOverdue(Instant.now().minusSeconds(60), 100));
    assertThat(requeued).isEqualTo(2);
    assertThat(scheduler.scheduled(tenant))
        .extracting(InflightTimer::taskId)
        .contains(overdue.transactionId() + ":expiry", overdueCommit.transactionId());
  }

  private void fireUntilAcknowledged(String transactionId) {
    for (int i = 0; i < 50; i++) {
      if (fire(transactionId, InflightAction.VOID).acknowledge()) {
        return;
      }
    }
    throw new AssertionError("timer never acknowledged");
  }

  private void manualVoid(String transactionId) {
    for (int i = 0; i < 50; i++) {
      try {
        now(transactionId, InflightAction.VOID, null);
        return;
      } catch (LedgerException e) {
        if (e.code() == ErrorCode.TXN_ALREADY_VOIDED) {
          return;
        }
        if (e.code() != ErrorCode.GEN_RESOURCE_LOCKED) {
          throw e;
        }
      }
    }
    throw new AssertionError("manual void never settled");
  }

  private TaskOutcome fire(String transactionId, InflightAction action) {
    return inflight.runTimer(new InflightTimer(tenant, transactionId, action, Instant.now()));
  }

  private Transaction hold(@Nullable Instant expiry, @Nullable Instant commit) {
    TransactionServiceIT.Builder b =
        TransactionServiceIT.txn("100", src, dst).allowOverdraft().inflight();
    if (expiry != null) {
      b.expiresAt(expiry);
    }
    if (commit != null) {
      b.commitsAt(commit);
    }
    return as(() -> transactions.record(b.build()));
  }

  private void now(String id, InflightAction action, @Nullable Long precise) {
    as(() ->
        inflight.act(
            new InflightActionRequest(
                id,
                action,
                null,
                precise == null ? null : BigInteger.valueOf(precise),
                null,
                true)));
  }

  private void assertBalances(
      long srcBalance, long srcInflight, long dstBalance, long dstInflight) {
    Balance s = as(() -> balances.get(src, false));
    Balance d = as(() -> balances.get(dst, false));
    assertThat(s.balance()).as("source balance").isEqualTo(BigInteger.valueOf(srcBalance));
    assertThat(s.inflightBalance())
        .as("source inflight")
        .isEqualTo(BigInteger.valueOf(srcInflight));
    assertThat(d.balance()).as("destination balance").isEqualTo(BigInteger.valueOf(dstBalance));
    assertThat(d.inflightBalance())
        .as("destination inflight")
        .isEqualTo(BigInteger.valueOf(dstInflight));
  }

  private double count(String name, String... tags) {
    return meters.find(name).tags(tags).counters().stream().mapToDouble(c -> c.count()).sum();
  }

  private String balance(String ledger) {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  /** {@code task_id|action|due_at} of the INFLIGHT_TIMER outbox rows of {@code transactionId}. */
  private static List<String> timerEvents(String transactionId) {
    return query(
        "SELECT (payload->>'task_id') || '|' || (payload->>'action') || '|' || (payload->>'due_at')"
            + " FROM ledger.outbox_events WHERE event_type = 'INFLIGHT_TIMER'"
            + " AND payload->>'transaction_id' = ?",
        transactionId);
  }

  private static List<String> children(String parentId) {
    return query(
        "SELECT status FROM ledger.transactions WHERE parent_transaction = ? ORDER BY created_at, id",
        parentId);
  }

  private static String sumOfChildren(String parentId) {
    return query(
            "SELECT SUM(precise_amount)::text FROM ledger.transactions WHERE parent_transaction = ?",
            parentId)
        .getFirst();
  }

  private static List<String> outbox(String childId) {
    List<String> rows =
        new ArrayList<>(
            query(
                "SELECT event_type FROM ledger.outbox_events"
                    + " WHERE payload->>'transaction_id' = ?",
                childId));
    RecordingLedgerEventSink.ofTransaction(childId).forEach(e -> rows.add("EVENT:" + e));
    return rows;
  }

  private static List<String> query(String sql, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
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
