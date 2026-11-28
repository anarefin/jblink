package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.CoalescingRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Coalescing at the processor seam (04 §3.5; ticket 19) against PostgreSQL. Ports Jblink {@code
 * transaction_batch_test.go} (scope fallbacks, the reference prefetch) and {@code
 * transaction_coalescing_coverage_test.go} ({@code TestHotLaneCoalescing_EndToEnd}, {@code
 * TestHotLaneCoalescing_CurrencyIsolation}, the eligibility gates), plus the batch's own
 * guarantees: queued-debit checks (ticket 16), per-sibling rejection (ticket 15), per-source order
 * (D-4), atomicity when the worker dies mid-batch, and no double spend under contention (10 §4).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "logging.level.com.jblink.ledger.service.impl.QueuedBatchApplier=DEBUG"
    })
@Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
class QueuedCoalescingIT extends CoalescingSupport {

  @MockitoSpyBean CoalescingRepository coalescing;
  @Autowired TransactionRepository rows;
  @Autowired com.jblink.ledger.service.RefundService refunds;
  @Autowired MeterRegistry meters;
  @Autowired com.jblink.ledger.service.IdentityService identities;
  @Autowired com.jblink.ledger.service.LineageProcessor lineage;
  @Autowired com.jblink.ledger.service.LineageQueryService lineageQueries;

  @BeforeEach
  void setUp() {
    reset(coalescing);
    tenant(Map.of());
  }

  // TestHotLaneCoalescing_EndToEnd: the leader's task applies its queued sibling too.
  @Test
  void aLeaderAppliesItsQueuedSiblingsOnTheSamePairInOneBatch() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("5.55", src, dst).allowOverdraft());
    Transaction sibling = queue(txn("3.33", src, dst).allowOverdraft());
    double batches = batches("success");

    TaskOutcome outcome = process(leader);

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(outcome.queueCopy()).isNotNull();
    assertThat(outcome.queueCopy().reference()).isEqualTo(leader.reference() + "_q");
    Transaction siblingCopy = byReference(sibling.reference() + "_q");
    assertThat(siblingCopy.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(siblingCopy.parentTransaction()).isEqualTo(sibling.transactionId());
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(-888));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(888));
    assertThat(get(dst).version()).isEqualTo(2);
    assertThat(batches("success")).isEqualTo(batches + 1);

    // 04 §3.5 step 7: the sibling's own task finds its child and is acknowledged.
    TaskOutcome later = process(sibling);
    assertThat(later.kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(888));
  }

  // Ticket 28 (03 §4 step 9): a coalesced batch writes one MONITOR_EVAL row per balance it wrote,
  // carrying the amounts and version of that single batch write.
  @Test
  void aCoalescedBatchWritesOneMonitorEvaluationPerBalanceAsOfTheBatchWrite() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("5.55", src, dst).allowOverdraft());
    queue(txn("3.33", src, dst).allowOverdraft());

    process(leader);

    assertThat(monitorEvaluations(src)).containsExactly("2|-888|888");
    assertThat(monitorEvaluations(dst)).containsExactly("2|888|0");
  }

  // Item 13 (ticket 37): a coalesced batch writes the LINEAGE event of every copy it applies that
  // touches a tracked balance, and processing them mirrors the whole batch into the shadows.
  @Test
  void aCoalescedBatchWritesTheLineageEventOfEachAppliedCopy() {
    String identity =
        as(() ->
                identities.create(
                    new com.jblink.ledger.service.model.IdentityFields(
                        null,
                        "Coalesced",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        Map.of())))
            .identityId();
    String tracked =
        as(() ->
                balances.create(
                    new com.jblink.ledger.service.model.NewBalance(
                        ledger, "USD", identity, 100L, null, true, "FIFO", Map.of())))
            .balanceId();
    String src = balance();
    Map<String, Object> stripe = Map.of("JBLINK_LINEAGE_PROVIDER", "stripe");
    Transaction leader = queue(txn("5.55", src, tracked).allowOverdraft().metaData(stripe));
    Transaction sibling = queue(txn("3.33", src, tracked).allowOverdraft().metaData(stripe));

    process(leader);

    List<String> copies =
        List.of(
            byReference(leader.reference() + "_q").transactionId(),
            byReference(sibling.reference() + "_q").transactionId());
    List<String[]> events = lineageEvents(copies);
    assertThat(events).extracting(e -> e[1]).containsExactlyInAnyOrderElementsOf(copies);
    for (String[] e : events) {
      TenantContext.callAs(
          tenant,
          () -> {
            lineage.process(
                Long.parseLong(e[0]),
                tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readValue(
                        e[2], new tools.jackson.core.type.TypeReference<Map<String, Object>>() {}));
            return null;
          });
      completed(Long.parseLong(e[0]));
    }
    var providers = as(() -> lineageQueries.balanceLineage(tracked)).providers();
    assertThat(providers)
        .singleElement()
        .satisfies(p -> {
          assertThat(p.provider()).isEqualTo("stripe");
          assertThat(p.amount()).isEqualTo(BigInteger.valueOf(888));
        });
  }

  /** Marks the outbox event delivered, as the relay does after a successful dispatch. */
  private static void completed(long id) {
    try (java.sql.Connection c =
            com.jblink.ledger.testsupport.LedgerContainers.superuserConnection();
        java.sql.PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now()"
                    + " WHERE id = ?")) {
      ps.setLong(1, id);
      ps.executeUpdate();
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** {@code id}, {@code transaction_id} and payload of the LINEAGE events of {@code copies}. */
  private static List<String[]> lineageEvents(List<String> copies) {
    String sql =
        "SELECT id::text, payload->>'transaction_id', payload::text FROM ledger.outbox_events"
            + " WHERE event_type = 'LINEAGE' AND payload->>'transaction_id' = ANY (?) ORDER BY id";
    try (java.sql.Connection c =
            com.jblink.ledger.testsupport.LedgerContainers.superuserConnection();
        java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setArray(1, c.createArrayOf("text", copies.toArray()));
      List<String[]> rows = new ArrayList<>();
      try (java.sql.ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(new String[] {rs.getString(1), rs.getString(2), rs.getString(3)});
        }
      }
      return rows;
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** {@code version|balance|debit_balance} of the MONITOR_EVAL rows of {@code balanceId}. */
  private static List<String> monitorEvaluations(String balanceId) {
    String sql =
        "SELECT (payload->>'version') || '|' || (payload->>'balance') || '|'"
            + " || (payload->>'debit_balance') FROM ledger.outbox_events"
            + " WHERE event_type = 'MONITOR_EVAL' AND aggregate_id = ? ORDER BY id";
    try (java.sql.Connection c =
            com.jblink.ledger.testsupport.LedgerContainers.superuserConnection();
        java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, balanceId);
      List<String> rows = new ArrayList<>();
      try (java.sql.ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
      }
      return rows;
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  // TestTryRecordQueuedTransactionBatchSkipsWithoutSiblingTransactions.
  @Test
  void aLeaderWithoutSiblingsIsAppliedAlone() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    double skipped = batches("skipped");

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(batches("skipped")).isEqualTo(skipped + 1);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
  }

  // TestBuildQueuedCoalescingBatchFallsBackToSourceScope.
  @Test
  void withNoSiblingOnThePairTheSourceScopeIsTried() {
    String src = balance();
    Transaction leader = queue(txn("1", src, balance()).allowOverdraft());
    Transaction other = queue(txn("2", src, balance()).allowOverdraft());

    process(leader);

    assertThat(copyStatus(other)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(-300));
  }

  // TestBuildQueuedCoalescingBatchFallsBackToDestinationScope: many sources, one hot destination.
  @Test
  void withNoSiblingOnThePairOrSourceTheDestinationScopeIsTried() {
    String dst = balance();
    Transaction leader = queue(txn("1", funded("10"), dst));
    Transaction fromA = queue(txn("2", funded("10"), dst));
    Transaction fromB = queue(txn("3", funded("10"), dst));

    process(leader);

    assertThat(copyStatus(fromA)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copyStatus(fromB)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(600));
  }

  // TestHotLaneCoalescing_CurrencyIsolation: a sibling in another currency never joins.
  @Test
  void aSiblingInAnotherCurrencyIsNotCoalesced() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("10", src, dst).allowOverdraft());
    Transaction eur = storeLike(leader, "EUR", false);

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(byReference(eur.reference()).status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(copyStatus(eur)).isNull();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(-1000));
  }

  // Ticket 22: a refund queued behind its still-QUEUED original never joins a batch, so it is not
  // applied before the original; its own task waits, and applies once the original did.
  @Test
  void aRefundWaitingOnItsOriginalIsNotBatchApplied() {
    String a = balance();
    String b = balance();
    Transaction original = queue(txn("4", a, b).allowOverdraft());
    Transaction leader = queue(txn("1", b, a).allowOverdraft());
    Transaction refund =
        as(() ->
            refunds.refund(
                com.jblink.ledger.service.model.RefundRequest.of(original.transactionId())));
    assertThat(refund.status()).isEqualTo(TransactionStatus.QUEUED);

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(copyStatus(refund)).isNull();
    assertThat(process(refund).kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(process(original).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(process(refund).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(balanceOf(a)).isEqualTo(BigInteger.valueOf(100));
  }

  // TestCanCoalesceQueuedOriginal_Coverage: an atomic row never joins.
  @Test
  void anAtomicSiblingIsNotCoalesced() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    Transaction atomic = queue(txn("1", src, dst).allowOverdraft().atomic());

    process(leader);

    assertThat(copyStatus(atomic)).isNull();
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    assertThat(process(atomic).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
  }

  // Tickets 20 and 21 in a batch: an inflight sibling is held (an INFLIGHT copy, inflight sums)
  // and its expiry timer event commits with the batch, as on the single path.
  @Test
  void anInflightSiblingIsHeldWithItsTimerInTheBatch() {
    String src = balance();
    String dst = balance();
    java.time.Instant expiry = java.time.Instant.parse("2031-01-01T00:00:00Z");
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    Transaction hold = queue(txn("2", src, dst).allowOverdraft().inflight().expiresAt(expiry));

    process(leader);

    Transaction copy = byReference(hold.reference() + "_q");
    assertThat(copy.status()).isEqualTo(TransactionStatus.INFLIGHT);
    assertThat(get(dst).inflightCreditBalance()).isEqualTo(BigInteger.valueOf(200));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    assertThat(timerEvents(copy.transactionId()))
        .containsExactly(copy.transactionId() + ":expiry|void|" + expiry);
    assertThat(process(hold).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
  }

  /** {@code task_id|action|due_at} of the INFLIGHT_TIMER outbox rows of {@code transactionId}. */
  private static List<String> timerEvents(String transactionId) {
    String sql =
        "SELECT (payload->>'task_id') || '|' || (payload->>'action') || '|' || (payload->>'due_at')"
            + " FROM ledger.outbox_events WHERE event_type = 'INFLIGHT_TIMER'"
            + " AND payload->>'transaction_id' = ?";
    try (java.sql.Connection c =
            com.jblink.ledger.testsupport.LedgerContainers.superuserConnection();
        java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, transactionId);
      List<String> rows = new ArrayList<>();
      try (java.sql.ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
      }
      return rows;
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  // 03 §14, ticket 15: a sibling that fails its funds check is rejected on its own; the others
  // still apply and the balances only carry what was applied.
  @Test
  void aSiblingFailingItsFundsCheckIsRejectedAloneAndTheRestApply() {
    String src = funded("100");
    String dst = balance();
    Transaction leader = queue(txn("30", src, dst));
    Transaction fits = queue(txn("50", src, dst));
    Transaction tooBig = queue(txn("40", src, dst));
    Transaction small = queue(txn("10", src, dst));

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(copyStatus(fits)).isEqualTo(TransactionStatus.APPLIED);
    Transaction rejected = byReference(tooBig.reference() + "_q");
    assertThat(rejected.status()).isEqualTo(TransactionStatus.REJECTED);
    assertThat(rejected.metaData())
        .containsEntry(QueueCopies.REJECTION_REASON, "insufficient funds in source balance");
    assertThat(copyStatus(small)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(1000));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(9000));
    assertThat(process(tooBig).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
  }

  // Ticket 15 / D-4: a failure the policy would retry leaves that sibling queued, and the later
  // siblings of its source wait behind it; each then meets its own outcome in order.
  @Test
  void aSiblingLeftQueuedHoldsBackTheLaterSiblingsOfItsSource() {
    siblingPolicy.leaveQueued = true;
    String src = funded("100");
    String dst = balance();
    Transaction leader = queue(txn("30", src, dst));
    Transaction tooBig = queue(txn("80", src, dst));
    Transaction small = queue(txn("10", src, dst));

    process(leader);

    assertThat(copyStatus(tooBig)).isNull();
    assertThat(copyStatus(small)).isNull();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(7000));
    TaskOutcome failed = process(tooBig);
    assertThat(failed.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(insufficientFunds(failed)).isTrue();
    assertThat(process(small).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
  }

  // D-4: a sibling from another source joins a destination batch only if nothing earlier of its
  // own source is still pending.
  @Test
  void aSiblingWhoseSourceHasAnEarlierPendingRowIsNotCoalesced() {
    String dst = balance();
    String other = funded("10");
    Transaction earlierElsewhere = queue(txn("1", other, balance()));
    Transaction leader = queue(txn("1", funded("10"), dst));
    Transaction blocked = queue(txn("1", other, dst));
    Transaction free = queue(txn("1", funded("10"), dst));

    process(leader);

    assertThat(copyStatus(blocked)).isNull();
    assertThat(copyStatus(free)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copyStatus(earlierElsewhere)).isNull();
  }

  // Ticket 16: with queued checks on, each member counts only the debits still pending at its
  // turn (never those the batch already applied), as the single path would one by one.
  @Test
  void queuedChecksInABatchCountOnlyDebitsStillPending() {
    tenant(Map.of("enable_queued_checks", true));
    String src = funded("100");
    String dst = balance();
    Transaction leader = queue(txn("30", src, dst));
    Transaction second = queue(txn("30", src, dst));
    Transaction third = queue(txn("30", src, dst));

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(copyStatus(second)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copyStatus(third)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(1000));
  }

  // Ticket 16 x 19: with queued checks on, a batched sibling is refused for the queued debits its
  // source still has pending outside the batch, as the single path would refuse it; the leader
  // and the batch go on.
  @Test
  void aBatchedSiblingIsRefusedForItsSourcesPendingQueuedDebits() {
    tenant(Map.of("enable_queued_checks", true));
    String dst = balance();
    String other = funded("100");
    String elsewhere = balance();
    Transaction leader = queue(txn("10", funded("100"), dst));
    Transaction sibling = queue(txn("60", other, dst));
    Transaction pendingElsewhere = queue(txn("50", other, elsewhere));

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(copyStatus(sibling)).isEqualTo(TransactionStatus.REJECTED);
    assertThat(byReference(sibling.reference() + "_q").metaData())
        .containsEntry(QueueCopies.REJECTION_REASON, "insufficient funds in source balance");
    assertThat(copyStatus(pendingElsewhere)).isNull();
    assertThat(balanceOf(other)).isEqualTo(BigInteger.valueOf(10000));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(1000));
    assertThat(process(pendingElsewhere).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(balanceOf(elsewhere)).isEqualTo(BigInteger.valueOf(5000));
  }

  // Ticket 16: the leader's own queued check fails, so the batch falls back and the leader gets
  // the single path's failure; nothing is written.
  @Test
  void aLeaderFailingItsQueuedCheckFallsBackToItsOwnFailure() {
    tenant(Map.of("enable_queued_checks", true));
    String src = funded("100");
    String dst = balance();
    Transaction leader = queue(txn("60", src, dst));
    Transaction second = queue(txn("60", src, dst));
    double failures = batches("failure");

    TaskOutcome outcome = process(leader);

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(insufficientFunds(outcome)).isTrue();
    assertThat(copyStatus(second)).isNull();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10000));
    assertThat(batches("failure")).isEqualTo(failures + 1);
  }

  // TestValidateQueuedBatchTransactionReferenceUsesPrefetchedSet: a sibling whose copy reference
  // is already taken is left out of the batch (its own task is then already processed).
  @Test
  void aSiblingWhoseCopyReferenceIsTakenIsLeftOut() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    Transaction taken = queue(txn("1", src, dst).allowOverdraft());
    queue(
        txn("7", balance(), balance()).allowOverdraft().sync().reference(taken.reference() + "_q"));
    Transaction next = queue(txn("1", src, dst).allowOverdraft());

    process(leader);

    assertThat(copyStatus(next)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(200));
    assertThat(process(taken).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
  }

  // Kill a worker mid-batch: nothing commits, and the redelivered tasks apply every transaction
  // exactly once.
  @Test
  void aWorkerDyingMidBatchCommitsNothingAndRedeliveryAppliesEachOnce() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    Transaction second = queue(txn("2", src, dst).allowOverdraft());
    Transaction third = queue(txn("3", src, dst).allowOverdraft());
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              throw new WorkerKilled();
            })
        .when(coalescing)
        .updateBalances(any());

    assertThatThrownBy(() -> process(leader)).isInstanceOf(WorkerKilled.class);

    assertThat(copyStatus(leader)).isNull();
    assertThat(copyStatus(second)).isNull();
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.ZERO);
    assertThat(get(dst).version()).isEqualTo(1);

    reset(coalescing);
    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(process(second).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(process(third).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(600));
  }

  // A batch-level failure (a stale version) falls back to the leader alone (04 §3.5 step 6).
  @Test
  void aBatchLevelFailureFallsBackToTheLeaderAlone() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    Transaction second = queue(txn("2", src, dst).allowOverdraft());
    doAnswer(invocation -> java.util.Set.of()).when(coalescing).updateBalances(any());

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    reset(coalescing);
    assertThat(copyStatus(second)).isNull();
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    assertThat(process(second).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(300));
  }

  // 10 §4 "coalescing under contention": many queued debits on one source with limited funds and
  // many credits into one hot destination, processed concurrently as several partitions would.
  // Final balances equal the sum of APPLIED copies, nothing is applied twice, and every failing
  // transaction is REJECTED on its own.
  @Test
  void coalescingUnderContentionNeverDoubleSpends() throws Exception {
    String hotSource = funded("100");
    String hotDestination = balance();
    List<Transaction> parents = new ArrayList<>();
    for (int i = 0; i < 30; i++) {
      parents.add(queue(txn("7", hotSource, i % 2 == 0 ? hotDestination : balance())));
      parents.add(queue(txn("1", funded("1"), hotDestination)));
    }

    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<TaskOutcome.Kind>> results = new ArrayList<>();
      for (Transaction parent : parents) {
        results.add(pool.submit(() -> settleRetryingLocks(parent)));
      }
      for (Future<TaskOutcome.Kind> result : results) {
        assertThat(result.get()).isNotEqualTo(TaskOutcome.Kind.FAILED);
      }
    }

    BigInteger debited = BigInteger.ZERO;
    BigInteger credited = BigInteger.ZERO;
    int applied = 0;
    for (Transaction parent : parents) {
      List<TransactionEntity> children = children(parent);
      assertThat(children).as("one terminal child per parent").hasSize(1);
      TransactionEntity child = children.get(0);
      assertThat(child.getStatus()).isIn(TransactionStatus.APPLIED, TransactionStatus.REJECTED);
      if (child.getStatus() == TransactionStatus.APPLIED) {
        if (hotSource.equals(child.getSource())) {
          debited = debited.add(child.getPreciseAmount());
          applied++;
        }
        if (hotDestination.equals(child.getDestination())) {
          credited = credited.add(child.getPreciseAmount());
        }
      }
    }
    assertThat(applied).isEqualTo(14); // floor(100 / 7)
    assertThat(balanceOf(hotSource)).isEqualTo(BigInteger.valueOf(10000).subtract(debited));
    assertThat(balanceOf(hotSource).signum()).isGreaterThanOrEqualTo(0);
    assertThat(balanceOf(hotDestination)).isEqualTo(credited);
  }

  /** Settles a task, retrying lock contention and version conflicts as ticket 15 would. */
  private TaskOutcome.Kind settleRetryingLocks(Transaction parent) throws InterruptedException {
    for (int attempt = 0; attempt < 50; attempt++) {
      TaskOutcome.Kind kind = settle(parent);
      if (kind != TaskOutcome.Kind.FAILED || copyStatus(parent) != null) {
        return kind == TaskOutcome.Kind.FAILED ? TaskOutcome.Kind.ALREADY_PROCESSED : kind;
      }
      Thread.sleep(20);
    }
    return TaskOutcome.Kind.FAILED;
  }

  private List<TransactionEntity> children(Transaction parent) {
    return as(() ->
        rows.findAll().stream()
            .filter(r -> parent.transactionId().equals(r.getParentTransaction()))
            .toList());
  }

  /** A QUEUED row like {@code template}, stored past the API's checks (and its refusals). */
  private Transaction storeLike(Transaction template, String currency, boolean inflight) {
    PreparedTransaction other =
        new PreparedTransaction(
            "txn_" + java.util.UUID.randomUUID(),
            null,
            "ref_" + java.util.UUID.randomUUID(),
            template.amount(),
            template.preciseAmount(),
            template.precision(),
            currency,
            "stored",
            java.util.Objects.requireNonNull(template.source()),
            java.util.Objects.requireNonNull(template.destination()),
            template.allowOverdraft(),
            java.math.BigDecimal.ZERO,
            inflight,
            false,
            false,
            TransactionStatus.QUEUED,
            "",
            template.createdAt().plusMillis(1),
            template.effectiveDate(),
            null,
            null,
            null,
            template.metaData());
    return as(
        () -> TransactionRows.toModel(rows.saveAndFlush(TransactionRows.toEntity(other)), false));
  }

  private double batches(String result) {
    return meters
        .find(QueuedBatchApplier.BATCH_TOTAL_METRIC)
        .tag("result", result)
        .counters()
        .stream()
        .mapToDouble(c -> c.count())
        .sum();
  }

  static final class WorkerKilled extends Error {
    private static final long serialVersionUID = 1L;
  }
}
