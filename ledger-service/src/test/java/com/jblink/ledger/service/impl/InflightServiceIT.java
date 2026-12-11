package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.InProcessInflightActionQueue;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionResult;
import com.jblink.ledger.service.model.InflightActionTask;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Inflight commit and void against PostgreSQL (03 §7 IF-1..IF-9; 10 §4). Ports Jblink {@code
 * transaction_test.go} ({@code TestInflightTransactionFlowWithSkipQueue*}, {@code
 * TestTwoInflightTransactionsCommitOneVoidCommitted}, {@code
 * TestInflightTransaction*OvercommitValidation}, {@code TestCommitWorkerFullFlow}, {@code
 * TestVoidWorkerFullFlow}, {@code TestInflightTransactionWithOverdraftOnCommit}) and {@code
 * api/inflight_queue_test.go} ({@code TestRunInflightActionByParent_PartialCommitIdempotent}) at
 * the service seam. Every hold is 100.00 at precision 100 (precise 10000) unless stated.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, InflightServiceIT.Meters.class})
class InflightServiceIT {

  @Autowired InflightService inflight;
  @Autowired TransactionService transactions;
  @Autowired SplitTransactionService splits;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired MetadataService metadata;
  @Autowired InProcessInflightActionQueue queue;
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
    tenant = tenants.create(NewTenant.named("inflight", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance();
    dst = balance();
  }

  // TestInflightTransactionFlowWithSkipQueueThenCommit.
  @Test
  void aFullCommitWritesAnAppliedChildAndMovesTheHoldIntoTheBalances() {
    Transaction hold = hold("100");

    Transaction child = now(hold.transactionId(), InflightAction.COMMIT, null, null);

    assertThat(child.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(child.parentTransaction()).isEqualTo(hold.transactionId());
    assertThat(child.transactionId()).startsWith("txn_").isNotEqualTo(hold.transactionId());
    assertThat(child.reference()).startsWith("ref_");
    assertThat(child.preciseAmount()).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(child.inflight()).isFalse();
    assertThat(child.metaData()).doesNotContainKey("inflight");
    assertBalances(-10_000, 0, 10_000, 0);
    assertThat(statusOf(hold.transactionId())).isEqualTo("INFLIGHT");
    assertCode(
        () -> now(hold.transactionId(), InflightAction.COMMIT, null, null),
        ErrorCode.TXN_ALREADY_COMMITTED,
        "cannot commit. Transaction already committed");
  }

  // TestInflightTransactionFlowWithSkipQueueThenPartialCommit.
  @Test
  void partialCommitsSettleTheHoldStepByStep() {
    Transaction hold = hold("100");

    Transaction first = now(hold.transactionId(), InflightAction.COMMIT, 3000L, null);
    assertBalances(-3000, -7000, 3000, 7000);
    Transaction second = now(hold.transactionId(), InflightAction.COMMIT, null, null);

    assertThat(first.preciseAmount()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(second.preciseAmount()).isEqualTo(BigInteger.valueOf(7000));
    assertBalances(-10_000, 0, 10_000, 0);
    assertThat(children(hold.transactionId())).containsExactly("APPLIED", "APPLIED");
  }

  // TestInflightTransactionFlowWithSkipQueueThenPartialCommitThenVoid: the void releases only the
  // remainder; a second void is TXN_ALREADY_VOIDED, and so is a commit after it.
  @Test
  void aVoidAfterAPartialCommitReleasesTheRemainder() {
    Transaction hold = hold("100");
    now(hold.transactionId(), InflightAction.COMMIT, 4000L, null);

    Transaction voided = now(hold.transactionId(), InflightAction.VOID, null, null);

    assertThat(voided.status()).isEqualTo(TransactionStatus.VOID);
    assertThat(voided.preciseAmount()).isEqualTo(BigInteger.valueOf(6000));
    assertBalances(-4000, 0, 4000, 0);
    assertCode(
        () -> now(hold.transactionId(), InflightAction.VOID, null, null),
        ErrorCode.TXN_ALREADY_VOIDED,
        "transaction has already been voided");
    assertCode(
        () -> now(hold.transactionId(), InflightAction.COMMIT, null, null),
        ErrorCode.TXN_ALREADY_VOIDED,
        "transaction has already been voided");
    assertThat(children(hold.transactionId())).containsExactly("APPLIED", "VOID");
  }

  // TestInflightTransactionFlowWithSkipQueueThenVoid.
  @Test
  void aVoidReleasesTheWholeHold() {
    Transaction hold = hold("100");

    Transaction voided = now(hold.transactionId(), InflightAction.VOID, null, null);

    assertThat(voided.status()).isEqualTo(TransactionStatus.VOID);
    assertBalances(0, 0, 0, 0);
  }

  // TestTwoInflightTransactionsCommitOneVoidCommitted.
  @Test
  void twoHoldsCommitOneVoidTheOtherAndTheCommittedOneCannotBeVoided() {
    Transaction higher = hold("200");
    Transaction lower = hold("100");
    assertBalances(0, -30_000, 0, 30_000);

    now(lower.transactionId(), InflightAction.COMMIT, null, null);
    assertBalances(-10_000, -20_000, 10_000, 20_000);
    assertCode(
        () -> now(lower.transactionId(), InflightAction.VOID, null, null),
        ErrorCode.TXN_ALREADY_COMMITTED,
        "cannot void. Transaction already committed");
    assertBalances(-10_000, -20_000, 10_000, 20_000);

    now(higher.transactionId(), InflightAction.VOID, null, null);
    assertBalances(-10_000, 0, 10_000, 0);
    assertThat(children(higher.transactionId())).containsExactly("VOID");
    assertThat(children(lower.transactionId())).containsExactly("APPLIED");
  }

  // TestInflightTransactionWithOvercommitValidation and ...WithPartialOvercommitValidation.
  @Test
  void overcommitsAreRefusedAndChangeNothing() {
    Transaction hold = hold("100");
    assertCode(
        () -> now(hold.transactionId(), InflightAction.COMMIT, 10_001L, null),
        ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED,
        "cannot commit more than the original transaction amount");
    assertBalances(0, -10_000, 0, 10_000);

    now(hold.transactionId(), InflightAction.COMMIT, 6000L, null);
    assertCode(
        () -> now(hold.transactionId(), InflightAction.COMMIT, 5000L, null),
        ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED,
        "cannot commit more than the remaining amount. Available: USD40, Requested: USD50");
    assertBalances(-6000, -4000, 6000, 4000);
    Transaction rest = now(hold.transactionId(), InflightAction.COMMIT, 4000L, null);
    assertThat(rest.preciseAmount()).isEqualTo(BigInteger.valueOf(4000));
  }

  // A commit amount in major units is converted with the hold's precision.
  @Test
  void aCommitAmountIsConvertedWithTheHoldsPrecision() {
    Transaction hold = hold("100");

    Transaction child =
        as(() ->
                inflight.act(
                    new InflightActionRequest(
                        hold.transactionId(),
                        InflightAction.COMMIT,
                        new BigDecimal("12.34"),
                        null,
                        null,
                        true)))
            .transaction();

    assertThat(child.preciseAmount()).isEqualTo(BigInteger.valueOf(1234));
    assertCode(
        () ->
            as(() ->
                inflight.act(
                    new InflightActionRequest(
                        hold.transactionId(),
                        InflightAction.COMMIT,
                        new BigDecimal("0.001"),
                        null,
                        null,
                        true))),
        ErrorCode.TXN_INVALID_AMOUNT,
        "commit amount must be positive");
  }

  // IF-6.
  @Test
  void aTransactionThatIsNotInflightOrUnknownIsRefused() {
    Transaction applied =
        as(() ->
            transactions.record(TransactionServiceIT.txn("1", src, dst).allowOverdraft().build()));
    assertCode(
        () -> now(applied.transactionId(), InflightAction.COMMIT, null, null),
        ErrorCode.TXN_NOT_INFLIGHT,
        "transaction is not in inflight status");
    assertCode(
        () -> now("txn_missing", InflightAction.VOID, null, null),
        ErrorCode.TXN_NOT_FOUND,
        "not found");
  }

  // IF-8: a repeated action with its reference replays the child; another amount under that
  // reference, or another action, is 409.
  @Test
  void aRepeatedReferenceReplaysTheChildAndAConflictingReuseIs409() {
    Transaction hold = hold("100");
    String reference = "capture_" + UUID.randomUUID();

    Transaction first = now(hold.transactionId(), InflightAction.COMMIT, 3000L, reference);
    Transaction again = now(hold.transactionId(), InflightAction.COMMIT, 3000L, reference);

    assertThat(first.reference()).isEqualTo(reference);
    assertThat(again.transactionId()).isEqualTo(first.transactionId());
    assertCode(
        () -> now(hold.transactionId(), InflightAction.COMMIT, 2000L, reference),
        ErrorCode.TXN_DUPLICATE_REFERENCE,
        "reference " + reference + " has already been used");
    assertCode(
        () -> now(hold.transactionId(), InflightAction.VOID, null, reference),
        ErrorCode.TXN_DUPLICATE_REFERENCE,
        "has already been used");
    assertBalances(-3000, -7000, 3000, 7000);

    String voidReference = "void_" + UUID.randomUUID();
    Transaction voided = now(hold.transactionId(), InflightAction.VOID, null, voidReference);
    assertThat(now(hold.transactionId(), InflightAction.VOID, null, voidReference).transactionId())
        .isEqualTo(voided.transactionId());
    assertBalances(-3000, 0, 3000, 0);
  }

  // 10 §4: N identical commits with one reference race; exactly one APPLIED child.
  @Test
  void concurrentIdenticalCommitsApplyOnce() throws Exception {
    Transaction hold = hold("100");
    String reference = "capture_" + UUID.randomUUID();
    int n = 12;
    List<Future<String>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < n; i++) {
        results.add(
            pool.submit(() -> {
              for (int attempt = 0; ; attempt++) {
                try {
                  return now(hold.transactionId(), InflightAction.COMMIT, 3000L, reference)
                      .transactionId();
                } catch (ResourceLockedException e) {
                  if (attempt > 50) {
                    throw e;
                  }
                }
              }
            }));
      }
      Set<String> ids = new HashSet<>();
      for (Future<String> f : results) {
        ids.add(f.get());
      }
      assertThat(ids).hasSize(1);
    }
    assertThat(children(hold.transactionId())).containsExactly("APPLIED");
    assertBalances(-3000, -7000, 3000, 7000);
  }

  // Each commit and void writes its event and monitor outbox rows in its own transaction, and
  // counts ledger.inflight.commit.total / .void.total (09 §2).
  @Test
  void commitsAndVoidsWriteTheirOutboxRowsAndAreCounted() {
    double commits = count(InflightServiceImpl.COMMIT_METRIC);
    double voids = count(InflightServiceImpl.VOID_METRIC);
    Transaction hold = hold("100");

    Transaction committed = now(hold.transactionId(), InflightAction.COMMIT, 1000L, null);
    Transaction voided = now(hold.transactionId(), InflightAction.VOID, null, null);

    assertThat(outbox(committed.transactionId()))
        .containsExactlyInAnyOrder("EVENT:transaction.applied", "MONITOR_EVAL", "MONITOR_EVAL");
    assertThat(outbox(voided.transactionId()))
        .containsExactlyInAnyOrder("EVENT:transaction.void", "MONITOR_EVAL", "MONITOR_EVAL");
    assertThat(count(InflightServiceImpl.COMMIT_METRIC)).isEqualTo(commits + 1);
    assertThat(count(InflightServiceImpl.VOID_METRIC)).isEqualTo(voids + 1);
  }

  // IF-7, TestInflightCommit_QueuedByDefault: queued, the hold stays INFLIGHT, a second action
  // while the first is pending is 409. TestCommitWorkerFullFlow: the worker then commits it.
  @Test
  void aQueuedCommitIsAppliedByTheWorkerAndASecondOneWhilePendingIs409() {
    Transaction hold = hold("100");

    InflightActionResult queued = queued(hold.transactionId(), InflightAction.COMMIT, null, null);

    assertThat(queued.queued()).isTrue();
    assertThat(queued.transaction().status()).isEqualTo(TransactionStatus.INFLIGHT);
    assertThat(queued.transaction().transactionId()).isEqualTo(hold.transactionId());
    assertBalances(0, -10_000, 0, 10_000);
    assertCode(
        () -> queued(hold.transactionId(), InflightAction.VOID, null, null),
        ErrorCode.GEN_CONFLICT,
        "already queued");

    List<InflightActionTask> tasks = queue.take(tenant);
    assertThat(tasks)
        .singleElement()
        .satisfies(t -> {
          assertThat(t.taskId()).isEqualTo("inflight-action:" + hold.transactionId());
          assertThat(t.actionId()).startsWith("act_");
        });
    TaskOutcome outcome = inflight.runQueued(tasks.getFirst());

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    Transaction child = java.util.Objects.requireNonNull(outcome.queueCopy());
    assertThat(child.reference())
        .isEqualTo(hold.transactionId() + "_commit_" + tasks.getFirst().actionId());
    assertBalances(-10_000, 0, 10_000, 0);
  }

  // TestVoidWorkerFullFlow.
  @Test
  void aQueuedVoidIsAppliedByTheWorker() {
    Transaction hold = hold("100");
    queued(hold.transactionId(), InflightAction.VOID, null, null);

    TaskOutcome outcome = inflight.runQueued(queue.take(tenant).getFirst());

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertBalances(0, 0, 0, 0);
    assertThat(children(hold.transactionId())).containsExactly("VOID");
  }

  // TestRunInflightActionByParent_PartialCommitIdempotent: a redelivered partial commit has no
  // second effect.
  @Test
  void aRedeliveredQueuedPartialCommitAppliesOnce() {
    Transaction hold = hold("100");
    queued(hold.transactionId(), InflightAction.COMMIT, 5000L, null);
    InflightActionTask task = queue.take(tenant).getFirst();

    assertThat(inflight.runQueued(task).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertBalances(-5000, -5000, 5000, 5000);
    assertThat(inflight.runQueued(task).acknowledge()).isTrue();
    assertBalances(-5000, -5000, 5000, 5000);
    assertThat(children(hold.transactionId())).containsExactly("APPLIED");
  }

  // api/inflight_reference_test.go QueuedRepeatAnsweredSynchronously / QueuedReuse...Conflicts:
  // a queued repeat of a settled reference is answered at once with the child, not queued.
  @Test
  void aQueuedRepeatOfASettledReferenceIsAnsweredWithTheChild() {
    Transaction hold = hold("100");
    String reference = "capture_" + UUID.randomUUID();
    Transaction first = now(hold.transactionId(), InflightAction.COMMIT, 3000L, reference);

    InflightActionResult repeat =
        queued(hold.transactionId(), InflightAction.COMMIT, 3000L, reference);

    assertThat(repeat.queued()).isFalse();
    assertThat(repeat.transaction().transactionId()).isEqualTo(first.transactionId());
    assertThat(queue.take(tenant)).isEmpty();
    assertCode(
        () -> queued(hold.transactionId(), InflightAction.COMMIT, 2000L, reference),
        ErrorCode.TXN_DUPLICATE_REFERENCE,
        "has already been used");
  }

  // A queued action and a sync repeat of its reference race: one child, one effect.
  @Test
  void aQueuedActionAndASyncRepeatOfItsReferenceApplyOnce() {
    Transaction hold = hold("100");
    String reference = "capture_" + UUID.randomUUID();
    queued(hold.transactionId(), InflightAction.COMMIT, 3000L, reference);

    Transaction sync = now(hold.transactionId(), InflightAction.COMMIT, 3000L, reference);
    TaskOutcome worker = inflight.runQueued(queue.take(tenant).getFirst());

    assertThat(worker.acknowledge()).isTrue();
    assertThat(children(hold.transactionId())).containsExactly("APPLIED");
    assertThat(sync.reference()).isEqualTo(reference);
    assertBalances(-3000, -7000, 3000, 7000);
  }

  // IF-1 on the worker path, then commit by the QUEUED parent's id (TestInflightTransactionFlow
  // AsyncPolled): the action reaches the queue copy.
  @Test
  void aQueuedHoldIsCommittedThroughItsParentsId() {
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("100", src, dst)
                    .allowOverdraft()
                    .inflight()
                    .skipQueue(false)
                    .build()));
    assertThat(parent.status()).isEqualTo(TransactionStatus.QUEUED);
    TaskOutcome applied =
        processor.process(
            new TransactionTask(
                tenant,
                "txn_" + UUID.randomUUID(),
                parent.transactionId(),
                Instant.now(),
                0,
                null));
    assertThat(java.util.Objects.requireNonNull(applied.queueCopy()).status())
        .isEqualTo(TransactionStatus.INFLIGHT);
    assertBalances(0, -10_000, 0, 10_000);

    Transaction child = now(parent.transactionId(), InflightAction.COMMIT, null, null);

    assertThat(child.parentTransaction()).isEqualTo(applied.queueCopy().transactionId());
    assertBalances(-10_000, 0, 10_000, 0);
  }

  // D-14 with holds (ticket 16): a queued hold counts as queued_debit until the worker writes its
  // INFLIGHT copy, then as inflight_debit, never both; voiding it frees the funds.
  @Test
  void aQueuedHoldIsCountedOnceAgainstLaterSyncDebits() {
    as(() ->
        transactions.record(
            TransactionServiceIT.txn("100", "@World", src).allowOverdraft().build()));
    String other = balance();
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("100", src, dst).inflight().skipQueue(false).build()));
    assertCode(
        () -> as(() -> transactions.record(TransactionServiceIT.txn("1", src, other).build())),
        ErrorCode.TXN_INSUFFICIENT_FUNDS,
        "insufficient funds");

    TaskOutcome applied =
        processor.process(
            new TransactionTask(
                tenant,
                "txn_" + UUID.randomUUID(),
                parent.transactionId(),
                Instant.now(),
                0,
                null));
    assertThat(applied.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(get(src).inflightDebitBalance()).isEqualTo(BigInteger.valueOf(10_000));
    assertCode(
        () -> as(() -> transactions.record(TransactionServiceIT.txn("1", src, other).build())),
        ErrorCode.TXN_INSUFFICIENT_FUNDS,
        "insufficient funds");

    now(parent.transactionId(), InflightAction.VOID, null, null);
    Transaction spent =
        as(() -> transactions.record(TransactionServiceIT.txn("100", src, other).build()));
    assertThat(spent.status()).isEqualTo(TransactionStatus.APPLIED);
  }

  // TestInflightTransactionWithOverdraftOnCommit: a queued hold the worker could not apply has no
  // INFLIGHT leg, so committing its parent is refused and nothing moves.
  @Test
  void aQueuedHoldThatWasNeverAppliedCannotBeCommitted() {
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("1000", src, dst).inflight().skipQueue(false).build()));
    TaskOutcome failed =
        processor.process(
            new TransactionTask(
                tenant,
                "txn_" + UUID.randomUUID(),
                parent.transactionId(),
                Instant.now(),
                0,
                null));
    assertThat(failed.kind()).isEqualTo(TaskOutcome.Kind.FAILED);

    assertCode(
        () -> now(parent.transactionId(), InflightAction.COMMIT, null, null),
        ErrorCode.TXN_NOT_INFLIGHT,
        "not in inflight status");
    assertBalances(0, 0, 0, 0);
  }

  // 03 §5, IF-5 (TestInflightCommit_QueuedMultiSourceParent): an action on a split's id settles
  // every inflight leg, sync and queued.
  @Test
  void anActionOnASplitSettlesEveryLeg() {
    String other = balance();
    var split =
        as(() ->
            splits.record(
                new NewSplitTransaction(
                    TransactionServiceIT.txn("20", "", dst).allowOverdraft().inflight().build(),
                    List.of(
                        new Distribution(src, "50%", "", ""),
                        new Distribution(other, "left", "", "")),
                    List.of())));
    assertThat(split.transaction().status()).isEqualTo(TransactionStatus.INFLIGHT);
    assertThat(get(dst).inflightCreditBalance()).isEqualTo(BigInteger.valueOf(2000));

    InflightActionResult queued =
        queued(split.transaction().transactionId(), InflightAction.COMMIT, null, null);
    assertThat(queued.queued()).isTrue();
    assertThat(queued.transaction().transactionId()).isEqualTo(split.transaction().transactionId());
    assertThat(inflight.runQueued(queue.take(tenant).getFirst()).kind())
        .isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(get(src).balance()).isEqualTo(BigInteger.valueOf(-1000));
    assertThat(get(other).balance()).isEqualTo(BigInteger.valueOf(-1000));
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(2000));
    assertThat(get(dst).inflightBalance()).isZero();
    assertCode(
        () -> now(split.transaction().transactionId(), InflightAction.VOID, null, null),
        ErrorCode.TXN_ALREADY_COMMITTED,
        "already committed");
  }

  // Security: QUEUED_PARENT_TRANSACTION is server-owned. A client that plants it, at create or
  // through a metadata update, does not make its own hold a leg of another hold's action.
  @Test
  void aClientPlantedQueuedParentLinkHasNoEffectOnAnotherHoldsAction() {
    Transaction victim = hold("100");
    Map<String, Object> planted = Map.of("QUEUED_PARENT_TRANSACTION", victim.transactionId());
    NewTransaction base =
        TransactionServiceIT.txn("50", src, dst).allowOverdraft().inflight().build();
    Transaction atCreate = as(() -> transactions.record(withMeta(base, planted)));
    Transaction patched = hold("30");
    as(() -> metadata.update(patched.transactionId(), planted));
    assertThat(atCreate.metaData()).doesNotContainKey("QUEUED_PARENT_TRANSACTION");

    now(victim.transactionId(), InflightAction.COMMIT, null, null);
    assertThatThrownBy(() -> queued(victim.transactionId(), InflightAction.VOID, null, null))
        .isInstanceOf(LedgerException.class);

    assertThat(children(victim.transactionId())).containsExactly("APPLIED");
    assertThat(children(atCreate.transactionId())).isEmpty();
    assertThat(children(patched.transactionId())).isEmpty();
    assertBalances(-10_000, -8000, 10_000, 8000);
  }

  private static NewTransaction withMeta(NewTransaction t, Map<String, Object> metaData) {
    return new NewTransaction(
        t.amount(),
        t.preciseAmount(),
        t.precision(),
        t.reference(),
        t.description(),
        t.currency(),
        t.source(),
        t.destination(),
        t.allowOverdraft(),
        t.overdraftLimit(),
        t.inflight(),
        t.atomic(),
        t.skipQueue(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        metaData);
  }

  private Transaction hold(String amount) {
    return as(() ->
        transactions.record(
            TransactionServiceIT.txn(amount, src, dst).allowOverdraft().inflight().build()));
  }

  private Transaction now(
      String id, InflightAction action, @Nullable Long precise, @Nullable String reference) {
    return as(() -> inflight.act(request(id, action, precise, reference, true))).transaction();
  }

  private InflightActionResult queued(
      String id, InflightAction action, @Nullable Long precise, @Nullable String reference) {
    return as(() -> inflight.act(request(id, action, precise, reference, false)));
  }

  private static InflightActionRequest request(
      String id,
      InflightAction action,
      @Nullable Long precise,
      @Nullable String reference,
      boolean skipQueue) {
    return new InflightActionRequest(
        id,
        action,
        null,
        precise == null ? null : BigInteger.valueOf(precise),
        reference,
        skipQueue);
  }

  private void assertBalances(
      long srcBalance, long srcInflight, long dstBalance, long dstInflight) {
    Balance s = get(src);
    Balance d = get(dst);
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

  private Balance get(String id) {
    return as(() -> balances.get(id, false));
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private String statusOf(String transactionId) {
    return query("SELECT status FROM ledger.transactions WHERE transaction_id = ?", transactionId)
        .getFirst();
  }

  /** The statuses of the children of {@code parentId}, oldest first. */
  private static List<String> children(String parentId) {
    return query(
        "SELECT status FROM ledger.transactions WHERE parent_transaction = ? ORDER BY created_at, id",
        parentId);
  }

  /** The outbox rows of a child by type, and its ledger events as {@code EVENT:<event>}. */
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

  private static void assertCode(Runnable call, ErrorCode code, String message) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code))
        .hasMessageContaining(message);
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
