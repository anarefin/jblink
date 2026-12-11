package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BulkTransactionService;
import com.jblink.ledger.service.InProcessAtomicBatchMarks;
import com.jblink.ledger.service.InProcessBalanceLocker;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.BalanceLockKeys;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.MutableClock;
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
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * Bulk transactions against PostgreSQL (03 §11 BK-1..BK-6; ticket 23). Ports Jblink {@code
 * transaction_bulk_test.go} ({@code TestCreateBulkTransactions_SemaphoreSaturated}), {@code
 * transaction_core_coverage_test.go} ({@code TestRollbackBatch_RefundsNonInflightBatch}, {@code
 * TestRollbackBatch_VoidsInflightBatch}, {@code
 * TestCreateBulkTransactions_SkipQueueAtomicReportsAppliedRefunds}, {@code
 * TestRejectTransaction_AtomicBatchItemWaitsForTheMark}) and {@code transaction_test.go} ({@code
 * TestCreateBulkTransactionsSyncNonAtomic}, {@code ...SyncAtomicSuccess}, {@code
 * ...NonAtomicPartialFailure}, {@code ...Async}, {@code ...InflightAsync}) at the service seam.
 * Amounts are at precision 100.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.bulk.max-items=5",
      "ledger.bulk.max-legs=6",
      "ledger.transaction.lock-wait-timeout=20s"
    })
@Import({LedgerContainersConfiguration.class, BulkTransactionServiceIT.Clocks.class})
class BulkTransactionServiceIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }
  }

  @Autowired MutableClock clock;
  @Autowired QueuedTransactionRecovery recovery;

  @Autowired BulkTransactionService bulk;
  @Autowired TransactionService transactions;
  @Autowired SplitTransactionService splits;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired QueuedTransactionRejecter rejecter;
  @Autowired AtomicBatches atomicBatches;
  @Autowired InProcessAtomicBatchMarks marks;
  @Autowired InProcessBalanceLocker locker;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;
  String funding;
  String src;
  String dst;

  @BeforeEach
  void tenant() {
    clock.set(Instant.now());
    tenant = tenants.create(NewTenant.named("bulk", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    funding = balance("USD");
    src = balance("USD");
    dst = balance("USD");
    // The source holds 100.00.
    as(() ->
        transactions.record(
            TransactionServiceIT.txn("100", funding, src).allowOverdraft().build()));
  }

  // BK-1: TXN_BULK_EMPTY and TXN_BULK_LIMIT_EXCEEDED, and nothing is written.
  @Test
  void anEmptyOrOversizedBatchIsRefusedAndWritesNothing() {
    assertCode(() -> submit(false, false, true, false), ErrorCode.TXN_BULK_EMPTY, "empty");
    NewTransaction[] six =
        IntStream.range(0, 6).mapToObj(i -> pay("1", src, dst)).toArray(NewTransaction[]::new);
    assertCode(
        () -> submit(false, false, true, false, six),
        ErrorCode.TXN_BULK_LIMIT_EXCEEDED,
        "max is 5");
    assertThat(balanceOf(dst)).isZero();

    // 3 plain items and a 4-way split are 7 legs > ledger.bulk.max-legs (6).
    NewSplitTransaction wide =
        splitItem(
            "4", src, true, dist(dst, "1"), dist(dst, "1"), dist(dst, "1"), dist(dst, "left"));
    assertCode(
        () ->
            submitWithSplits(
                false,
                true,
                pay("1", src, dst, true),
                pay("1", src, dst, true),
                pay("1", src, dst, true),
                wide.transaction(),
                wide),
        ErrorCode.TXN_BULK_LIMIT_EXCEEDED,
        "too many transaction legs");
    assertThat(balanceOf(dst)).isZero();
  }

  // TestCreateBulkTransactionsSyncNonAtomic, BK-1, BK-3: serial, in order, under one batch id.
  @Test
  void aSyncBatchAppliesItsItemsInOrderUnderOneBatchId() {
    BulkResult result =
        submit(
            false,
            false,
            true,
            false,
            pay("10", src, dst),
            pay("20", src, dst),
            pay("30", src, dst));

    assertThat(result.failure()).isNull();
    assertThat(result.status()).isEqualTo(BulkResult.APPLIED);
    assertThat(result.transactionCount()).isEqualTo(3);
    assertThat(result.batchId()).matches("bulk_[0-9a-f-]{36}");
    assertThat(items(result.batchId()))
        .containsExactly("APPLIED|1|1000", "APPLIED|2|2000", "APPLIED|3|3000");
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(4_000));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(6_000));
  }

  // BK-2: the top-level inflight flag makes every item a hold.
  @Test
  void theTopLevelInflightFlagAppliesToEveryItem() {
    BulkResult result = submit(false, true, true, false, pay("10", src, dst), pay("20", src, dst));

    assertThat(result.status()).isEqualTo(BulkResult.INFLIGHT);
    assertThat(items(result.batchId())).containsExactly("INFLIGHT|1|1000", "INFLIGHT|2|2000");
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(as(() -> balances.get(src, false)).inflightDebitBalance())
        .isEqualTo(BigInteger.valueOf(3_000));
  }

  // BK-4 with mixed items: the APPLIED one is refunded, the INFLIGHT one voided, and every
  // balance is back where it started (TestRollbackBatch_RefundsNonInflightBatch,
  // TestRollbackBatch_VoidsInflightBatch).
  @Test
  void anAtomicFailureRefundsAppliedItemsAndVoidsInflightOnes() {
    String other = balance("USD");
    BulkResult result =
        submit(
            true,
            false,
            true,
            false,
            pay("30", src, dst),
            hold("20", src, other),
            pay("500", src, dst));

    assertThat(result.status()).isEqualTo(BulkResult.FAILED);
    assertThat(Objects.requireNonNull(result.failure()).code())
        .isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS);
    assertThat(result.failure().message())
        .startsWith("failed to queue transactions[2] (Reference: ")
        .contains(
            "1 applied transaction(s) from this batch have been refunded and 1 inflight"
                + " transaction(s) voided; the remaining transactions will not be processed.");
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(balanceOf(dst)).isZero();
    var srcBalance = as(() -> balances.get(src, false));
    assertThat(srcBalance.inflightDebitBalance()).isZero();
    assertThat(as(() -> balances.get(other, false)).inflightCreditBalance()).isZero();
    List<String> rows = items(result.batchId());
    assertThat(rows).containsExactly("APPLIED|1|3000", "INFLIGHT|2|2000");
    List<String> ids = itemIds(result.batchId());
    assertThat(children(ids.get(0))).containsExactly("APPLIED|" + ids.get(0) + "_refund");
    assertThat(children(ids.get(1))).hasSize(1).allMatch(c -> c.startsWith("VOID|"));
  }

  // TestCreateBulkTransactions_SkipQueueAtomicReportsAppliedRefunds.
  @Test
  void anAtomicFailureReportsTheRefundsItApplied() {
    BulkResult first = submit(true, false, true, false, pay("50", src, dst), pay("500", src, dst));
    assertThat(Objects.requireNonNull(first.failure()).message())
        .contains("1 applied transaction(s) from this batch have been refunded");
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));

    BulkResult second = submit(true, false, true, false, pay("500", src, dst), pay("50", src, dst));
    assertThat(Objects.requireNonNull(second.failure()).message())
        .contains("Nothing from this batch had been applied, so nothing was refunded");
    assertThat(items(second.batchId())).isEmpty();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(balanceOf(dst)).isZero();
  }

  // TestCreateBulkTransactionsNonAtomicPartialFailure, BK-5.
  @Test
  void aNonAtomicFailureKeepsTheEarlierItemsAndSaysSo() {
    BulkResult result =
        submit(
            false,
            false,
            true,
            false,
            pay("40", src, dst),
            pay("500", src, dst),
            pay("1", src, dst));

    assertThat(Objects.requireNonNull(result.failure()).message())
        .contains("transactions[1]")
        .endsWith("Previous transactions were not rolled back.");
    assertThat(items(result.batchId())).containsExactly("APPLIED|1|4000");
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(4_000));
  }

  // A repeated item reference fails that item; replay (D-13) does not apply.
  @Test
  void aDuplicateItemReferenceFailsThatItem() {
    BulkResult result =
        submit(
            true,
            false,
            true,
            false,
            pay("10", src, dst, "ref_dup"),
            pay("10", src, dst, "ref_dup"));

    assertThat(Objects.requireNonNull(result.failure()).code())
        .isEqualTo(ErrorCode.TXN_DUPLICATE_REFERENCE);
    assertThat(balanceOf(dst)).isZero();
  }

  // BK-4, 04 §6 on the queued path: a worker rejection fails the batch, the applied item is
  // refunded, the next item is rejected unapplied, and the batch is reported once.
  @Test
  void aRejectedQueuedItemRollsBackItsAtomicBatch() {
    BulkResult result =
        submit(
            true,
            false,
            false,
            false,
            pay("30", src, dst),
            pay("500", src, dst),
            pay("10", src, dst));
    assertThat(result.status()).isEqualTo(BulkResult.APPLIED);
    List<String> ids = itemIds(result.batchId());
    assertThat(ids).hasSize(3);

    assertThat(process(ids.get(0)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(3_000));

    TaskOutcome refused = process(ids.get(1));
    assertThat(refused.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    as(() -> rejecter.reject(task(ids.get(1)), "insufficient funds", "insufficient_funds"));
    assertThat(balanceOf(dst)).isZero();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(marks.isFailed(tenant, result.batchId())).isTrue();

    TaskOutcome third = process(ids.get(2));
    assertThat(third.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(Objects.requireNonNull(third.failure()).getMessage())
        .isEqualTo(BulkBatches.BATCH_FAILED);
    assertThat(as(() -> atomicBatches.failed(ids.get(2)))).isTrue();
    as(() -> rejecter.reject(task(ids.get(2)), BulkBatches.BATCH_FAILED, "validation"));

    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(balanceOf(dst)).isZero();
    assertThat(webhooks(result.batchId())).containsExactly("bulk_transaction.failed");
  }

  // Jblink TestRecovery_StuckItemOfFailedAtomicBatchIsRejected (ticket 17's AtomicBatchCheck):
  // recovery rejects what is left of a failed batch instead of replaying it.
  @Test
  void recoveryRejectsTheStuckItemsOfAFailedAtomicBatch() {
    BulkResult result =
        submit(
            true,
            false,
            false,
            false,
            pay("30", src, dst),
            pay("500", src, dst),
            pay("10", src, dst));
    List<String> ids = itemIds(result.batchId());
    process(ids.get(0));
    as(() -> rejecter.reject(task(ids.get(1)), "insufficient funds", "insufficient_funds"));
    assertThat(as(() -> atomicBatches.failed(ids.get(2)))).as("check").isTrue();

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    // A rejection counts as settled ("recovered"), as in Jblink.
    assertThat(run.rejected()).isEqualTo(1);
    assertThat(run.failed()).isZero();
    assertThat(children(ids.get(2))).hasSize(1).allMatch(c -> c.startsWith("REJECTED|"));
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(balanceOf(dst)).isZero();
  }

  // A stuck item of a batch that has not failed is replayed as usual.
  @Test
  void recoveryReplaysTheStuckItemsOfAHealthyAtomicBatch() {
    BulkResult result = submit(true, false, false, false, pay("30", src, dst));

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    assertThat(run.recovered()).isEqualTo(1);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(3_000));
    assertThat(items(result.batchId())).containsExactly("QUEUED|1|3000");
  }

  // Jblink TestRecovery_LastItemOfAsyncAtomicBatchReportsTheBatch: recovery landing the last item
  // of a queued async atomic batch reports the batch, once.
  @Test
  void recoveryLandingTheLastItemOfAnAsyncAtomicBatchReportsTheBatch() {
    BulkResult result = submit(true, false, false, true, pay("10", src, dst), pay("20", src, dst));
    await().atMost(Duration.ofSeconds(20)).until(() -> itemIds(result.batchId()).size() == 2);
    awaitQuiet();
    process(itemIds(result.batchId()).getFirst());
    assertThat(webhooks(result.batchId())).isEmpty();

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    assertThat(run.recovered()).isEqualTo(1);
    assertThat(webhooks(result.batchId())).containsExactly("bulk_transaction.applied");
  }

  // Ticket 19: an item of a batch carries parent_transaction, so it never coalesces; each item
  // lands on its own task, under the batch lock when atomic.
  @Test
  void queuedBatchItemsAreNeverCoalesced() {
    for (boolean atomic : List.of(true, false)) {
      BulkResult result =
          submit(atomic, false, false, false, pay("1", src, dst), pay("2", src, dst));
      List<String> ids = itemIds(result.batchId());

      assertThat(process(ids.get(0)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
      assertThat(children(ids.get(1))).as("atomic=%s", atomic).isEmpty();
      assertThat(process(ids.get(1)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    }
  }

  // TestRejectTransaction_AtomicBatchItemWaitsForTheMark: no mark, no rejection, no rollback.
  @Test
  void aRejectionWaitsForTheBatchMark() {
    BulkResult result =
        submit(true, false, false, false, pay("30", src, dst), pay("500", src, dst));
    List<String> ids = itemIds(result.batchId());
    process(ids.get(0));

    marks.failNextMark();
    assertThatThrownBy(() ->
            as(() -> rejecter.reject(task(ids.get(1)), "insufficient funds", "insufficient_funds")))
        .isInstanceOf(IllegalStateException.class);
    assertThat(children(ids.get(1))).isEmpty();
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(3_000));

    as(() -> rejecter.reject(task(ids.get(1)), "insufficient funds", "insufficient_funds"));
    assertThat(balanceOf(dst)).isZero();
  }

  // Security review: a worker failing a queued item mid-request stops the sync items after it.
  @Test
  void aMixedAtomicBatchAppliesNoSyncItemOnceAQueuedItemFailed() {
    NewTransaction queued = pay("30", src, dst);
    NewTransaction sync = TransactionServiceIT.txn("20", src, dst).build();
    marks.failBatchAfterChecks(1);

    BulkResult result = submit(true, false, false, false, queued, sync);

    assertThat(result.status()).isEqualTo(BulkResult.FAILED);
    assertThat(Objects.requireNonNull(result.failure()).message())
        .contains("transactions[1]")
        .contains(BulkBatches.BATCH_FAILED);
    assertThat(items(result.batchId())).containsExactly("QUEUED|1|3000");
    String first = itemIds(result.batchId()).getFirst();
    assertThat(Objects.requireNonNull(process(first).failure()).getMessage())
        .isEqualTo(BulkBatches.BATCH_FAILED);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(balanceOf(dst)).isZero();
  }

  // The mark checked after the last item: a batch failed by the worker then is rolled back.
  @Test
  void aBatchFailedAfterItsLastItemIsRolledBack() {
    marks.failBatchAfterChecks(1);

    BulkResult result =
        submit(true, false, false, false, TransactionServiceIT.txn("20", src, dst).build());

    assertThat(result.status()).isEqualTo(BulkResult.FAILED);
    assertThat(Objects.requireNonNull(result.failure()).message())
        .startsWith(BulkBatches.BATCH_FAILED)
        .contains("1 applied transaction(s) from this batch have been refunded");
    assertThat(balanceOf(dst)).isZero();
  }

  // Security review: a failed mark never reports success; what was applied is still reversed.
  @Test
  void aMarkThatCannotBeSavedIsReportedAsAnIncompleteRollback() {
    marks.failNextMarks(3);

    BulkResult result = submit(true, false, true, false, pay("30", src, dst), pay("500", src, dst));

    assertThat(result.status()).isEqualTo(BulkResult.FAILED);
    assertThat(Objects.requireNonNull(result.failure()).message())
        .contains("Failed to roll back all transactions: " + BatchRollback.MARK_FAILED);
    assertThat(balanceOf(dst)).isZero();
    assertThat(marks.isRolledBack(tenant, result.batchId())).isFalse();
  }

  // A failure while the batch is still being accepted marks it, so the worker rejects what was
  // already queued, and every balance ends as it began.
  @Test
  void anAcceptanceFailureOfAQueuedAtomicBatchRejectsItsQueuedItems() {
    BulkResult result =
        submit(true, false, false, false, pay("30", src, dst), pay("10", src, "bln_missing"));
    assertThat(Objects.requireNonNull(result.failure()).code()).isEqualTo(ErrorCode.BAL_NOT_FOUND);
    String queued = itemIds(result.batchId()).getFirst();

    assertThat(Objects.requireNonNull(process(queued).failure()).getMessage())
        .isEqualTo(BulkBatches.BATCH_FAILED);
    assertThat(balanceOf(dst)).isZero();
  }

  // TestCreateBulkTransactionsAsync, ...InflightAsync, BK-6: 202-style result, then the event.
  @Test
  void anAsyncBatchReportsItsOutcomeAsAnEvent() {
    BulkResult applied = submit(false, false, true, true, pay("10", src, dst));
    assertThat(applied.status()).isEqualTo(BulkResult.PROCESSING);
    await().atMost(Duration.ofSeconds(20)).until(() -> !webhooks(applied.batchId()).isEmpty());
    assertThat(webhooks(applied.batchId())).containsExactly("bulk_transaction.applied");
    assertThat(payload(applied.batchId())).contains("transaction_count=1");

    BulkResult held = submit(false, true, true, true, pay("10", src, dst));
    await().atMost(Duration.ofSeconds(20)).until(() -> !webhooks(held.batchId()).isEmpty());
    assertThat(webhooks(held.batchId())).containsExactly("bulk_transaction.inflight");

    BulkResult failed = submit(true, false, true, true, pay("10", src, dst), pay("500", src, dst));
    await().atMost(Duration.ofSeconds(20)).until(() -> !webhooks(failed.batchId()).isEmpty());
    assertThat(webhooks(failed.batchId())).containsExactly("bulk_transaction.failed");
    assertThat(payload(failed.batchId())).contains("have been refunded");
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(1_000));
  }

  // BK-6 (Jblink trackQueuedAtomicBatch): a queued async atomic batch is reported once, by the
  // worker, when its last item has landed; a worker rejection reports only failed.
  @Test
  void aQueuedAsyncAtomicBatchIsReportedOnceItsItemsLand() {
    BulkResult ok = submit(true, false, false, true, pay("10", src, dst), pay("20", src, dst));
    await().atMost(Duration.ofSeconds(20)).until(() -> itemIds(ok.batchId()).size() == 2);
    awaitQuiet();
    assertThat(webhooks(ok.batchId())).isEmpty();
    List<String> okIds = itemIds(ok.batchId());
    assertThat(process(okIds.get(0)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(webhooks(ok.batchId())).isEmpty();
    assertThat(process(okIds.get(1)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(webhooks(ok.batchId())).containsExactly("bulk_transaction.applied");
    assertThat(payload(ok.batchId())).contains("transaction_count=2");

    BulkResult bad = submit(true, false, false, true, pay("10", src, dst), pay("500", src, dst));
    await().atMost(Duration.ofSeconds(20)).until(() -> itemIds(bad.batchId()).size() == 2);
    awaitQuiet();
    List<String> badIds = itemIds(bad.batchId());
    assertThat(process(badIds.get(0)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(process(badIds.get(1)).kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    as(() -> rejecter.reject(task(badIds.get(1)), "insufficient funds", "insufficient_funds"));
    assertThat(webhooks(bad.batchId())).containsExactly("bulk_transaction.failed");
  }

  /** Gives the background half of an async batch time to (wrongly) report it. */
  private static void awaitQuiet() {
    await().pollDelay(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() -> true);
  }

  // TestCreateBulkTransactions_SemaphoreSaturated, BK-6: the 101st running batch is 429.
  @Test
  void theHundredAndFirstConcurrentAsyncBatchIsRateLimited() throws InterruptedException {
    List<String> batches = new ArrayList<>();
    BalanceLocker.Held held =
        Objects.requireNonNull(
            locker.tryAcquire(
                BalanceLockKeys.of(tenant, List.of(src, dst)),
                Duration.ofSeconds(1),
                Duration.ofMinutes(1)));
    try {
      for (int i = 0; i < 100; i++) {
        batches.add(submit(false, false, true, true, pay("0.01", src, dst)).batchId());
      }
      assertCode(
          () -> submit(false, false, true, true, pay("0.01", src, dst)),
          ErrorCode.GEN_RATE_LIMITED,
          "too many async bulk operations in progress");
    } finally {
      held.close();
    }
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> batches.stream().allMatch(b -> !webhooks(b).isEmpty()));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    // A slot is free again.
    assertThat(submit(false, false, true, true, pay("0.01", src, dst)).status())
        .isEqualTo(BulkResult.PROCESSING);
  }

  // Jblink QueueTransaction (transaction_queue.go): a split item records one item per leg, each
  // under the batch with the item's sequence, referenced <ref>_<n>.
  @Test
  void aSyncBatchAppliesEachLegOfASplitItem() {
    String a = balance("USD");
    String b = balance("USD");
    NewSplitTransaction split = splitItem("60", src, true, dist(a, "50%"), dist(b, "left"));

    BulkResult result =
        submitWithSplits(false, true, split.transaction(), split, pay("5", src, dst, true));

    assertThat(result.status()).isEqualTo(BulkResult.APPLIED);
    assertThat(result.transactionCount()).isEqualTo(2);
    assertThat(items(result.batchId()))
        .containsExactly("APPLIED|1|3000", "APPLIED|1|3000", "APPLIED|2|500");
    assertThat(children(result.batchId()))
        .contains(
            "APPLIED|" + split.transaction().reference() + "_1",
            "APPLIED|" + split.transaction().reference() + "_2");
    assertThat(balanceOf(a)).isEqualTo(BigInteger.valueOf(3_000));
    assertThat(balanceOf(b)).isEqualTo(BigInteger.valueOf(3_000));
  }

  @Test
  void aQueuedBatchQueuesEachLegOfASplitItem() {
    String a = balance("USD");
    String b = balance("USD");
    NewSplitTransaction split = splitItem("60", src, false, dist(a, "50%"), dist(b, "left"));

    BulkResult result = submitWithSplits(false, false, split.transaction(), split);

    assertThat(items(result.batchId())).containsExactly("QUEUED|1|3000", "QUEUED|1|3000");
    for (String id : itemIds(result.batchId())) {
      assertThat(process(id).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    }
    assertThat(balanceOf(a)).isEqualTo(BigInteger.valueOf(3_000));
    assertThat(balanceOf(b)).isEqualTo(BigInteger.valueOf(3_000));
  }

  // BK-4 across legs: a later failing item rolls back every leg of an earlier split item, and a
  // failing leg rolls back the legs and items before it.
  @Test
  void anAtomicBatchRollsBackTheLegsOfItsSplitItems() {
    String a = balance("USD");
    String b = balance("USD");
    String euro = balance("EUR");
    NewSplitTransaction split = splitItem("60", src, true, dist(a, "50%"), dist(b, "left"));
    BulkResult failed =
        submitWithSplits(true, true, split.transaction(), split, pay("500", src, dst, true));
    assertThat(Objects.requireNonNull(failed.failure()).message())
        .contains("2 applied transaction(s) from this batch have been refunded");
    assertThat(balanceOf(a)).isZero();
    assertThat(balanceOf(b)).isZero();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));

    NewSplitTransaction mixed = splitItem("40", src, true, dist(a, "50%"), dist(euro, "left"));
    NewTransaction first = pay("10", src, dst, true);
    BulkResult legFailed = submitWithSplits(true, true, first, mixed.transaction(), mixed);
    assertThat(Objects.requireNonNull(legFailed.failure()).code())
        .isEqualTo(ErrorCode.TXN_VALIDATION_ERROR);
    assertThat(balanceOf(a)).isZero();
    assertThat(balanceOf(dst)).isZero();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
  }

  // BK-4 on the queued path: a worker rejection of one leg rolls back the batch's other legs.
  @Test
  void aRejectedLegRollsBackItsQueuedAtomicBatch() {
    String a = balance("USD");
    String b = balance("USD");
    NewSplitTransaction split = splitItem("60", src, false, dist(a, "50%"), dist(b, "left"));
    BulkResult result =
        submitWithSplits(true, false, split.transaction(), split, pay("500", src, dst));
    List<String> ids = itemIds(result.batchId());
    assertThat(ids).hasSize(3);

    assertThat(process(ids.get(0)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(process(ids.get(1)).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(process(ids.get(2)).kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    as(() -> rejecter.reject(task(ids.get(2)), "insufficient funds", "insufficient_funds"));

    assertThat(balanceOf(a)).isZero();
    assertThat(balanceOf(b)).isZero();
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
  }

  private BulkResult submitWithSplits(boolean atomic, boolean skipQueue, Object... entries) {
    List<NewTransaction> items = new ArrayList<>();
    Map<Integer, NewSplitTransaction> splitItems = new java.util.HashMap<>();
    for (Object entry : entries) {
      if (entry instanceof NewSplitTransaction s) {
        splitItems.put(items.size() - 1, s);
      } else {
        items.add((NewTransaction) entry);
      }
    }
    return as(() ->
        bulk.submit(new NewBulkTransaction(items, false, atomic, false, skipQueue, splitItems)));
  }

  private static NewSplitTransaction splitItem(
      String amount, String from, boolean skipQueue, Distribution... destinations) {
    return new NewSplitTransaction(
        TransactionServiceIT.txn(amount, from, "").skipQueue(skipQueue).build(),
        List.of(),
        List.of(destinations));
  }

  private static NewTransaction pay(String amount, String from, String to, boolean skipQueue) {
    return TransactionServiceIT.txn(amount, from, to).skipQueue(skipQueue).build();
  }

  // Ruling carry-over (Jblink transaction_queue.go:281): an atomic split rolls back its legs.
  @Test
  void anAtomicSplitRollsBackItsEarlierLegsWhenALegFails() {
    String a = balance("USD");
    String euro = balance("EUR");
    NewSplitTransaction split =
        new NewSplitTransaction(
            TransactionServiceIT.txn("60", src, "").atomic().build(),
            List.of(),
            List.of(dist(a, "50%"), dist(euro, "left")));

    assertCode(() -> as(() -> splits.record(split)), ErrorCode.TXN_VALIDATION_ERROR, "currency");

    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(balanceOf(a)).isZero();
  }

  // Without atomic the earlier legs stay applied (05 §6.2).
  @Test
  void aNonAtomicSplitKeepsItsEarlierLegs() {
    String a = balance("USD");
    String euro = balance("EUR");
    NewSplitTransaction split =
        new NewSplitTransaction(
            TransactionServiceIT.txn("60", src, "").build(),
            List.of(),
            List.of(dist(a, "50%"), dist(euro, "left")));

    assertCode(() -> as(() -> splits.record(split)), ErrorCode.TXN_VALIDATION_ERROR, "currency");

    assertThat(balanceOf(a)).isEqualTo(BigInteger.valueOf(3_000));
  }

  private BulkResult submit(
      boolean atomic, boolean inflight, boolean skipQueue, boolean async, NewTransaction... items) {
    return as(() ->
        bulk.submit(new NewBulkTransaction(List.of(items), inflight, atomic, async, skipQueue)));
  }

  private static NewTransaction pay(String amount, String from, String to) {
    return pay(amount, from, to, "ref_" + UUID.randomUUID());
  }

  private static NewTransaction pay(String amount, String from, String to, String reference) {
    return TransactionServiceIT.txn(amount, from, to).reference(reference).skipQueue(false).build();
  }

  private static NewTransaction hold(String amount, String from, String to) {
    return TransactionServiceIT.txn(amount, from, to).inflight().skipQueue(false).build();
  }

  private TaskOutcome process(String queuedId) {
    return processor.process(task(queuedId));
  }

  private TransactionTask task(String queuedId) {
    return new TransactionTask(
        tenant, "txn_" + UUID.randomUUID(), queuedId, Instant.now(), 0, null);
  }

  private static Distribution dist(String identifier, String distribution) {
    return new Distribution(identifier, distribution, "", "");
  }

  private BigInteger balanceOf(String id) {
    return as(() -> balances.get(id, false)).balance();
  }

  private String balance(String currency) {
    return as(() ->
            balances.create(
                new NewBalance(ledger, currency, null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> call) {
    return TenantContext.callAs(tenant, call::get);
  }

  private static void assertCode(Runnable call, ErrorCode code, String message) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code))
        .hasMessageContaining(message);
  }

  /** {@code status|sequence|precise_amount} of each item, in order. */
  private static List<String> items(String batchId) {
    return query(
        "SELECT status || '|' || (meta_data->>'sequence') || '|' || precise_amount"
            + " FROM ledger.transactions WHERE parent_transaction = ? ORDER BY id",
        batchId);
  }

  private static List<String> itemIds(String batchId) {
    return query(
        "SELECT transaction_id FROM ledger.transactions WHERE parent_transaction = ? ORDER BY id",
        batchId);
  }

  private static List<String> children(String parentId) {
    return query(
        "SELECT status || '|' || reference FROM ledger.transactions"
            + " WHERE parent_transaction = ? ORDER BY id",
        parentId);
  }

  /** The batch's {@code bulk_transaction.*} events (jledger ticket 03: no longer outbox rows). */
  private static List<String> webhooks(String batchId) {
    return RecordingLedgerEventSink.of(batchId).stream()
        .filter(e -> e.aggregateType().equals("bulk"))
        .map(RecordingLedgerEventSink.Event::event)
        .toList();
  }

  private static String payload(String batchId) {
    return RecordingLedgerEventSink.of(batchId).stream()
        .filter(e -> e.aggregateType().equals("bulk"))
        .findFirst()
        .orElseThrow()
        .payload()
        .toString();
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
}
