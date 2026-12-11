package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BulkInflightService;
import com.jblink.ledger.service.BulkTransactionService;
import com.jblink.ledger.service.InProcessInflightActionQueue;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.BulkInflightCode;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkInflightOutcome;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionTask;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Bulk inflight commit and void (03 §7 IF-12, BK-7) and the bulk-parent action (IF-10) against
 * PostgreSQL. Ports Jblink {@code transaction_inflight_bulk_test.go} ({@code
 * TestClassifyInflightError} as observed codes, {@code TestBulkInflightUpdate_InputValidation}) and
 * {@code api/inflight_queue_test.go TestInflightCommit_QueuedBulkBatchParent} at the service seam.
 * Every hold is 100.00 at precision 100 (precise 10000).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.lock-wait-timeout=300ms"
    })
@Import({
  com.jblink.ledger.testsupport.LedgerContainersConfiguration.class,
  BulkInflightServiceIT.Meters.class
})
class BulkInflightServiceIT {

  static final Instant LATER = Instant.now().plus(Duration.ofDays(1));

  @Autowired BulkInflightService bulkInflight;
  @Autowired InflightService inflight;
  @Autowired BulkTransactionService bulk;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired InProcessInflightActionQueue queue;
  @Autowired BalanceLocker locker;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  String tenant;
  String ledger;
  String src;
  String dst;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("bulk-inflight", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance();
    dst = balance();
  }

  // IF-12: a mixed commit batch; every item is answered on its own, in request order, and the
  // failures leave the others alone.
  @Test
  void aMixedCommitBatchReportsEveryItemAndSettlesTheValidOnes() {
    Transaction full = hold();
    Transaction partial = hold();
    Transaction voided = hold();
    act(voided, InflightAction.VOID);
    Transaction committed = hold();
    act(committed, InflightAction.COMMIT);
    Transaction overAmount = hold();
    Transaction plain =
        as(() ->
            transactions.record(TransactionServiceIT.txn("1", src, dst).allowOverdraft().build()));
    String unknown = "txn_" + UUID.randomUUID();
    double commits = count(InflightServiceImpl.COMMIT_METRIC);

    BulkInflightOutcome outcome =
        as(() ->
            bulkInflight.act(
                InflightAction.COMMIT,
                List.of(
                    BulkInflightItem.of(full.transactionId()),
                    new BulkInflightItem(partial.transactionId(), new BigDecimal("30"), null),
                    BulkInflightItem.of(voided.transactionId()),
                    BulkInflightItem.of(committed.transactionId()),
                    BulkInflightItem.of(unknown),
                    BulkInflightItem.of(plain.transactionId()),
                    new BulkInflightItem(
                        overAmount.transactionId(), null, BigInteger.valueOf(10_001))),
                true));

    assertThat(outcome.succeeded()).isEqualTo(2);
    assertThat(outcome.failed()).isEqualTo(5);
    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::transactionId)
        .containsExactly(
            full.transactionId(),
            partial.transactionId(),
            voided.transactionId(),
            committed.transactionId(),
            unknown,
            plain.transactionId(),
            overAmount.transactionId());
    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::status)
        .containsExactly(
            "succeeded", "succeeded", "failed", "failed", "failed", "failed", "failed");
    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::code)
        .containsExactly(
            null,
            null,
            BulkInflightCode.ALREADY_VOIDED,
            BulkInflightCode.ALREADY_COMMITTED,
            BulkInflightCode.NOT_FOUND,
            BulkInflightCode.NOT_INFLIGHT,
            BulkInflightCode.INVALID_AMOUNT);
    assertThat(outcome.results().get(2).message()).isEqualTo("transaction has already been voided");
    assertThat(outcome.results().get(3).message())
        .isEqualTo("cannot commit. Transaction already committed");
    assertThat(outcome.results().getFirst().message()).isNull();

    assertThat(childAmounts(full.transactionId())).containsExactly("APPLIED:10000");
    assertThat(childAmounts(partial.transactionId())).containsExactly("APPLIED:3000");
    assertThat(childAmounts(overAmount.transactionId())).isEmpty();
    // IF-5, 09 §2: each success is a single commit: its child, outbox rows and count.
    String child = childIds(full.transactionId()).getFirst();
    assertThat(outbox(child))
        .containsExactlyInAnyOrder("EVENT:transaction.applied", "MONITOR_EVAL", "MONITOR_EVAL");
    assertThat(count(InflightServiceImpl.COMMIT_METRIC)).isEqualTo(commits + 2);
  }

  @Test
  void aMixedVoidBatchReportsEveryItem() {
    Transaction open = hold();
    Transaction partlyCommitted = hold();
    actPrecise(partlyCommitted, 4000);
    Transaction voided = hold();
    act(voided, InflightAction.VOID);
    Transaction committed = hold();
    act(committed, InflightAction.COMMIT);
    double voids = count(InflightServiceImpl.VOID_METRIC);

    BulkInflightOutcome outcome =
        voidAll(
            true,
            open.transactionId(),
            partlyCommitted.transactionId(),
            voided.transactionId(),
            committed.transactionId(),
            "txn_" + UUID.randomUUID());

    assertThat(outcome.succeeded()).isEqualTo(2);
    assertThat(outcome.failed()).isEqualTo(3);
    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::code)
        .containsExactly(
            null,
            null,
            BulkInflightCode.ALREADY_VOIDED,
            BulkInflightCode.ALREADY_COMMITTED,
            BulkInflightCode.NOT_FOUND);
    assertThat(outcome.results().get(3).message())
        .isEqualTo("cannot void. Transaction already committed");
    assertThat(childAmounts(open.transactionId())).containsExactly("VOID:10000");
    assertThat(childAmounts(partlyCommitted.transactionId()))
        .containsExactly("APPLIED:4000", "VOID:6000");
    String child = childIds(open.transactionId()).getFirst();
    assertThat(outbox(child))
        .containsExactlyInAnyOrder("EVENT:transaction.void", "MONITOR_EVAL", "MONITOR_EVAL");
    assertThat(count(InflightServiceImpl.VOID_METRIC)).isEqualTo(voids + 2);
    // Five holds of 10000: 4000 + 10000 committed, the rest released.
    assertBalances(-14_000, 0, 14_000, 0);
  }

  // IF-12 LOCKED: an item whose hold is busy answers LOCKED after the lock wait; the others apply.
  @Test
  void aLockedItemIsReportedWhileTheOthersSucceed() throws Exception {
    Transaction busy = hold();
    Transaction free = hold();
    BalanceLocker.Held held =
        Objects.requireNonNull(
            locker.tryAcquire(
                List.of(InflightKeys.lock(tenant, busy.transactionId())),
                Duration.ofSeconds(1),
                Duration.ofMinutes(1)));
    BulkInflightOutcome outcome;
    try (held) {
      outcome = voidAll(true, busy.transactionId(), free.transactionId());
    }

    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::code)
        .containsExactly(BulkInflightCode.LOCKED, null);
    assertThat(outcome.results().getFirst().status()).isEqualTo("failed");
    assertThat(childIds(busy.transactionId())).isEmpty();
    assertThat(childAmounts(free.transactionId())).containsExactly("VOID:10000");
  }

  // IF-7, IF-12: queued mode queues each item (QUEUED); an item with an action already pending is
  // ALREADY_QUEUED; both count as succeeded; failures are still classified; nothing is applied.
  @Test
  void queuedModeQueuesEachItemAndReportsTheAlreadyQueuedOnes() {
    Transaction pending = hold();
    as(() ->
        inflight.act(
            new InflightActionRequest(
                pending.transactionId(), InflightAction.COMMIT, null, null, null, false)));
    Transaction fresh = hold();
    Transaction voided = hold();
    act(voided, InflightAction.VOID);

    BulkInflightOutcome outcome =
        voidAll(
            false,
            fresh.transactionId(),
            pending.transactionId(),
            voided.transactionId(),
            "txn_" + UUID.randomUUID());

    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::status)
        .containsExactly("queued", "queued", "failed", "failed");
    assertThat(outcome.results())
        .extracting(BulkInflightOutcome.Result::code)
        .containsExactly(
            BulkInflightCode.QUEUED,
            BulkInflightCode.ALREADY_QUEUED,
            BulkInflightCode.ALREADY_VOIDED,
            BulkInflightCode.NOT_FOUND);
    assertThat(outcome.results().get(1).message())
        .isEqualTo("a commit or void is already queued for this transaction");
    assertThat(outcome.succeeded()).isEqualTo(2);
    assertThat(outcome.failed()).isEqualTo(2);
    assertThat(childIds(fresh.transactionId())).isEmpty();

    List<InflightActionTask> tasks = queue.take(tenant);
    assertThat(tasks)
        .extracting(InflightActionTask::transactionId)
        .containsExactlyInAnyOrder(fresh.transactionId(), pending.transactionId());
    for (InflightActionTask task : tasks) {
      assertThat(inflight.runQueued(task).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    }
    assertThat(childAmounts(fresh.transactionId())).containsExactly("VOID:10000");
    assertThat(childAmounts(pending.transactionId())).containsExactly("APPLIED:10000");
  }

  // BK-7, TestBulkInflightUpdate_InputValidation: none, or more than 100, acts on nothing.
  @Test
  void anEmptyOrOversizedRequestIsRefusedAndActsOnNothing() {
    Transaction h = hold();
    List<BulkInflightItem> tooMany = new ArrayList<>();
    tooMany.add(BulkInflightItem.of(h.transactionId()));
    for (int i = 0; i < BulkInflightService.MAX_ITEMS; i++) {
      tooMany.add(BulkInflightItem.of("txn_" + i));
    }

    assertCode(
        () -> as(() -> bulkInflight.act(InflightAction.VOID, List.of(), true)),
        ErrorCode.TXN_BULK_EMPTY);
    assertCode(
        () -> as(() -> bulkInflight.act(InflightAction.VOID, tooMany, true)),
        ErrorCode.TXN_BULK_LIMIT_EXCEEDED);
    assertThat(childIds(h.transactionId())).isEmpty();
  }

  // 07 §2: another tenant's hold is NOT_FOUND and untouched.
  @Test
  void anotherTenantsHoldIsNotFound() {
    Transaction mine = hold();
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    BulkInflightOutcome outcome =
        TenantContext.callAs(
            other,
            () ->
                bulkInflight.act(
                    InflightAction.VOID, List.of(BulkInflightItem.of(mine.transactionId())), true));

    assertThat(outcome.results().getFirst().code()).isEqualTo(BulkInflightCode.NOT_FOUND);
    assertThat(childIds(mine.transactionId())).isEmpty();
  }

  // IF-10, TestInflightCommit_QueuedBulkBatchParent: the batch id of an inflight bulk addresses
  // every leg of the batch; a commit settles each, then the batch has nothing left.
  @Test
  void aBulkBatchIdCommitsEveryInflightLeg() {
    String batch = inflightBatch("7", "8");
    List<String> legs = legsOf(batch);
    assertThat(legs).hasSize(2);

    Transaction first =
        as(() ->
                inflight.act(
                    new InflightActionRequest(
                        batch, InflightAction.COMMIT, null, null, null, true)))
            .transaction();

    assertThat(first.parentTransaction()).isEqualTo(legs.getFirst());
    assertThat(childAmounts(legs.get(0))).containsExactly("APPLIED:700");
    assertThat(childAmounts(legs.get(1))).containsExactly("APPLIED:800");
    assertBalances(-1500, 0, 1500, 0);
    assertCode(
        () ->
            as(() ->
                inflight.act(
                    new InflightActionRequest(batch, InflightAction.VOID, null, null, null, true))),
        ErrorCode.TXN_ALREADY_COMMITTED);
  }

  @Test
  void aBulkBatchIdVoidsEveryInflightLegOnTheQueuedPath() {
    String batch = inflightBatch("7", "8");
    List<String> legs = legsOf(batch);

    var queued =
        as(() ->
            inflight.act(
                new InflightActionRequest(batch, InflightAction.VOID, null, null, null, false)));
    assertThat(queued.queued()).isTrue();
    assertThat(queued.transaction().transactionId()).isEqualTo(batch);

    InflightActionTask task = queue.take(tenant).getFirst();
    assertThat(inflight.runQueued(task).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(childAmounts(legs.get(0))).containsExactly("VOID:700");
    assertThat(childAmounts(legs.get(1))).containsExactly("VOID:800");
    assertBalances(0, 0, 0, 0);
  }

  // IF-10 with an amount (Jblink transaction_inflight.go InflightWorker: the one amount goes to
  // every
  // leg): each leg commits that amount, a leg that cannot take it is skipped.
  @Test
  void anAmountWithABulkBatchIdIsCommittedOnEveryLeg() {
    String batch = inflightBatch("7", "8");
    List<String> legs = legsOf(batch);

    as(() ->
        inflight.act(
            new InflightActionRequest(
                batch, InflightAction.COMMIT, new BigDecimal("5"), null, null, true)));
    assertThat(childAmounts(legs.get(0))).containsExactly("APPLIED:500");
    assertThat(childAmounts(legs.get(1))).containsExactly("APPLIED:500");

    // 2.50 more: the first leg has 2.00 left and is skipped; the second takes it.
    as(() ->
        inflight.act(
            new InflightActionRequest(
                batch, InflightAction.COMMIT, new BigDecimal("2.5"), null, null, true)));
    assertThat(childAmounts(legs.get(0))).containsExactly("APPLIED:500");
    assertThat(childAmounts(legs.get(1))).containsExactly("APPLIED:500", "APPLIED:250");
    assertBalances(-1250, -250, 1250, 250);
  }

  // IF-5: the action amount is converted at each leg's own precision, on the queued path as on
  // the sync one, so a queued partial commit moves the same money as the sync call.
  @Test
  void aQueuedPartialCommitConvertsTheAmountPerLegLikeTheSyncCall() {
    for (boolean skipQueue : List.of(true, false)) {
      String batch = mixedPrecisionBatch();
      List<String> legs = legsOf(batch);
      as(() ->
          inflight.act(
              new InflightActionRequest(
                  batch, InflightAction.COMMIT, new BigDecimal("1.5"), null, null, skipQueue)));
      if (!skipQueue) {
        InflightActionTask task = queue.take(tenant).getFirst();
        assertThat(inflight.runQueued(task).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
      }
      assertThat(childAmounts(legs.get(0)))
          .as("skip_queue=" + skipQueue)
          .containsExactly("APPLIED:150");
      assertThat(childAmounts(legs.get(1)))
          .as("skip_queue=" + skipQueue)
          .containsExactly("APPLIED:1500");
    }
  }

  /** An inflight batch of 7.00 at precision 100 and 8.000 at precision 1000, on fresh balances. */
  private String mixedPrecisionBatch() {
    List<com.jblink.ledger.service.model.NewTransaction> items =
        List.of(
            TransactionServiceIT.txn("7", balance(), balance()).allowOverdraft().build(),
            TransactionServiceIT.txn("8", balance(), balance())
                .precision(1000)
                .allowOverdraft()
                .build());
    return as(() -> bulk.submit(new NewBulkTransaction(items, true, false, false, true))).batchId();
  }

  // Ticket 21 x 24: an auto-expiry timer racing a bulk void applies exactly once per hold.
  @Test
  void anExpiryTimerRacingABulkVoidAppliesOnce() throws Exception {
    List<Transaction> holds = holdsExpiring(8);
    race(holds, InflightAction.VOID);
    for (Transaction h : holds) {
      assertThat(childAmounts(h.transactionId())).containsExactly("VOID:10000");
    }
    assertBalances(0, 0, 0, 0);
  }

  // ... and racing a bulk commit: one of them settles each hold, never both.
  @Test
  void anExpiryTimerRacingABulkCommitAppliesOnce() throws Exception {
    List<Transaction> holds = holdsExpiring(8);
    race(holds, InflightAction.COMMIT);
    long committed = 0;
    for (Transaction h : holds) {
      List<String> children = childAmounts(h.transactionId());
      assertThat(children).hasSize(1).first().isIn("VOID:10000", "APPLIED:10000");
      if (children.getFirst().startsWith("APPLIED")) {
        committed += 10_000;
      }
    }
    assertBalances(-committed, 0, committed, 0);
  }

  private void race(List<Transaction> holds, InflightAction bulkAction) throws Exception {
    List<Future<?>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      results.add(pool.submit(() -> bulkUntilSettled(holds, bulkAction)));
      for (Transaction h : holds) {
        results.add(pool.submit(() -> timerUntilAcknowledged(h.transactionId())));
      }
    }
    for (Future<?> f : results) {
      f.get();
    }
  }

  /** Bulk-acts on the holds, retrying LOCKED items, until every item has its final answer. */
  private void bulkUntilSettled(List<Transaction> holds, InflightAction action) {
    List<String> left = new ArrayList<>(holds.stream().map(Transaction::transactionId).toList());
    for (int i = 0; i < 50 && !left.isEmpty(); i++) {
      List<BulkInflightItem> items = left.stream().map(BulkInflightItem::of).toList();
      BulkInflightOutcome outcome = as(() -> bulkInflight.act(action, items, true));
      left.clear();
      for (BulkInflightOutcome.Result r : outcome.results()) {
        if (r.code() == BulkInflightCode.LOCKED) {
          left.add(r.transactionId());
        } else {
          assertThat(r.code())
              .isIn(null, BulkInflightCode.ALREADY_VOIDED, BulkInflightCode.ALREADY_COMMITTED);
        }
      }
    }
    assertThat(left).as("items still locked").isEmpty();
  }

  private void timerUntilAcknowledged(String transactionId) {
    for (int i = 0; i < 50; i++) {
      TaskOutcome outcome =
          inflight.runTimer(
              new InflightTimer(tenant, transactionId, InflightAction.VOID, Instant.now()));
      if (outcome.acknowledge()) {
        return;
      }
    }
    throw new AssertionError("timer never acknowledged");
  }

  private List<Transaction> holdsExpiring(int n) {
    List<Transaction> holds = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      holds.add(
          as(() ->
              transactions.record(
                  TransactionServiceIT.txn("100", src, dst)
                      .allowOverdraft()
                      .inflight()
                      .expiresAt(LATER)
                      .build())));
    }
    return holds;
  }

  /** A sync inflight bulk batch src → dst, one item per amount (major units, precision 100). */
  private String inflightBatch(String... amounts) {
    List<com.jblink.ledger.service.model.NewTransaction> items = new ArrayList<>();
    for (String amount : amounts) {
      items.add(TransactionServiceIT.txn(amount, src, dst).allowOverdraft().build());
    }
    BulkResult result =
        as(() -> bulk.submit(new NewBulkTransaction(items, true, false, false, true)));
    assertThat(result.status()).isEqualTo(BulkResult.INFLIGHT);
    return result.batchId();
  }

  private BulkInflightOutcome voidAll(boolean skipQueue, String... ids) {
    List<BulkInflightItem> items = java.util.Arrays.stream(ids).map(BulkInflightItem::of).toList();
    return as(() -> bulkInflight.act(InflightAction.VOID, items, skipQueue));
  }

  private Transaction hold() {
    return as(() ->
        transactions.record(
            TransactionServiceIT.txn("100", src, dst).allowOverdraft().inflight().build()));
  }

  private void act(Transaction hold, InflightAction action) {
    as(() ->
        inflight.act(
            new InflightActionRequest(hold.transactionId(), action, null, null, null, true)));
  }

  private void actPrecise(Transaction hold, long precise) {
    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(),
                InflightAction.COMMIT,
                null,
                BigInteger.valueOf(precise),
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

  private double count(String name) {
    return meters.find(name).counters().stream().mapToDouble(c -> c.count()).sum();
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private static List<String> legsOf(String batch) {
    return query(
        "SELECT transaction_id FROM ledger.transactions WHERE parent_transaction = ?"
            + " AND status = 'INFLIGHT' ORDER BY created_at, id",
        batch);
  }

  /** {@code STATUS:precise_amount} of the children of {@code parentId}, oldest first. */
  private static List<String> childAmounts(String parentId) {
    return query(
        "SELECT status || ':' || precise_amount::text FROM ledger.transactions"
            + " WHERE parent_transaction = ? ORDER BY created_at, id",
        parentId);
  }

  private static List<String> childIds(String parentId) {
    return query(
        "SELECT transaction_id FROM ledger.transactions WHERE parent_transaction = ?"
            + " ORDER BY created_at, id",
        parentId);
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

  private static void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
