package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.RefundService;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.SplitTransaction;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import org.springframework.context.annotation.Import;

/**
 * Refunds against PostgreSQL (03 §8; 10 §4). Ports Jblink {@code transaction_test.go} ({@code
 * TestStandardTransactionRefund}, {@code TestRefundWorkerFullFlow}, {@code
 * TestRefundAlreadyRefundedTransaction}), {@code transaction_core_coverage_test.go} ({@code
 * TestRefundTransaction_*}) and {@code api/transaction_refund_idempotence_test.go} at the service
 * seam. Amounts are at precision 100.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class RefundServiceIT {

  @Autowired RefundService refunds;
  @Autowired TransactionService transactions;
  @Autowired SplitTransactionService splits;
  @Autowired InflightService inflight;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired QueuedTransactionRejecter rejecter;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;
  String src;
  String dst;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("refunds", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance();
    dst = balance();
  }

  // TestStandardTransactionRefund, TestRefundTransaction_RestoresSourceBalance,
  // TestRefundTransaction_DeterministicReference.
  @Test
  void aSyncRefundOfAnAppliedTransactionMovesTheMoneyBack() {
    Transaction original = pay("100");
    assertBalances(-10_000, 10_000);

    Transaction refund = refundNow(original.transactionId());

    assertThat(refund.transactionId()).startsWith("txn_").isNotEqualTo(original.transactionId());
    assertThat(refund.reference()).isEqualTo(original.transactionId() + "_refund");
    assertThat(refund.parentTransaction()).isEqualTo(original.transactionId());
    assertThat(refund.source()).isEqualTo(dst);
    assertThat(refund.destination()).isEqualTo(src);
    assertThat(refund.allowOverdraft()).isTrue();
    assertThat(refund.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(refund.preciseAmount()).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(refund.metaData()).containsEntry("allow_overdraft", true);
    assertBalances(0, 0);
  }

  // TestRefundWorkerFullFlow: by default the refund is queued, then applied by the worker on the
  // refund's own source partition.
  @Test
  void aRefundIsQueuedByDefaultAndAppliedByTheWorker() {
    Transaction original = pay("100");

    Transaction refund = as(() -> refunds.refund(RefundRequest.of(original.transactionId())));

    assertThat(refund.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(refund.parentTransaction()).isEqualTo(original.transactionId());
    assertThat(enqueuedOn(refund.transactionId())).isEqualTo(dst);
    assertBalances(-10_000, 10_000);

    assertThat(process(refund).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertBalances(0, 0);
  }

  // 03 §8: the refund of a VOID is an inflight reversal.
  @Test
  void theRefundOfAVoidIsInflight() {
    Transaction hold =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("100", src, dst).allowOverdraft().inflight().build()));
    Transaction voided =
        as(() ->
                inflight.act(
                    new InflightActionRequest(
                        hold.transactionId(), InflightAction.VOID, null, null, null, true)))
            .transaction();

    Transaction refund = refundNow(voided.transactionId());

    assertThat(refund.status()).isEqualTo(TransactionStatus.INFLIGHT);
    assertThat(refund.inflight()).isTrue();
    assertThat(refund.source()).isEqualTo(dst);
    assertThat(get(dst).inflightDebitBalance()).isEqualTo(BigInteger.valueOf(10_000));
  }

  // TestRefundTransaction_RejectsNonRefundableStatus, TestRefundTransaction_RejectedTransaction
  // Fails: nothing is written.
  @Test
  void anInflightOrRejectedTransactionCannotBeRefunded() {
    Transaction hold =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("100", src, dst).allowOverdraft().inflight().build()));
    assertCode(
        () -> refundNow(hold.transactionId()),
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "cannot be refunded in status INFLIGHT");

    Transaction queued = queue("100", src, dst);
    TransactionTask task = taskFor(queued.transactionId());
    rejecter.reject(task, "insufficient funds", "insufficient_funds");
    assertCode(
        () -> refundNow(queued.transactionId()),
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "cannot be refunded in status REJECTED");
    assertCode(
        () -> refundNow(task.transactionId()),
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "cannot be refunded in status REJECTED");
    assertThat(children(hold.transactionId())).isEmpty();
    assertThat(children(task.transactionId())).isEmpty();
  }

  // TestRefundAlreadyRefundedTransaction, TestRefundTransaction_DoubleRefund,
  // TestRefundTwiceDoesNotReverseTheRefund.
  @Test
  void aSecondRefundIsRefusedAndDoesNotMoveMoney() {
    Transaction original = pay("100");
    refundNow(original.transactionId());

    assertCode(
        () -> refundNow(original.transactionId()),
        ErrorCode.TXN_ALREADY_REFUNDED,
        "transaction " + original.transactionId() + " has already been refunded");
    assertCode(
        () -> as(() -> refunds.refund(RefundRequest.of(original.transactionId()))),
        ErrorCode.TXN_ALREADY_REFUNDED,
        "has already been refunded");
    assertBalances(0, 0);
  }

  // TestRefundTransaction_NonexistentFails; another tenant's id is unknown too (RLS).
  @Test
  void anUnknownOrForeignTransactionIsNotFound() {
    Transaction original = pay("100");
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    assertCode(() -> refundNow("txn_" + UUID.randomUUID()), ErrorCode.TXN_NOT_FOUND, "not found");
    assertThatThrownBy(() ->
            TenantContext.callAs(
                other,
                () ->
                    refunds.refund(
                        new RefundRequest(original.transactionId(), true, null, Map.of(), false))))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_NOT_FOUND));
    assertBalances(-10_000, 10_000);
  }

  // TestRefundTransaction_ConcurrentSingleWinner: the refund lock serializes them.
  @Test
  void concurrentRefundsOfOneTransactionApplyOnce() throws Exception {
    Transaction original = pay("100");
    int n = 8;
    List<Future<String>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < n; i++) {
        boolean sync = i % 2 == 0;
        results.add(
            pool.submit(() -> {
              try {
                return as(() ->
                        refunds.refund(
                            new RefundRequest(
                                original.transactionId(), sync, null, Map.of(), false)))
                    .transactionId();
              } catch (LedgerException e) {
                return e.code().name();
              }
            }));
      }
    }
    List<String> outcomes = new ArrayList<>();
    for (Future<String> f : results) {
      outcomes.add(f.get());
    }
    assertThat(outcomes).filteredOn(o -> o.startsWith("txn_")).hasSize(1);
    assertThat(outcomes)
        .filteredOn(o -> !o.startsWith("txn_"))
        .hasSize(n - 1)
        .containsOnly("TXN_ALREADY_REFUNDED");
    assertThat(children(original.transactionId())).hasSize(1);
  }

  // TestPrepareRefund* end to end: the description replaces, the metadata merges, and the flags
  // stay server-owned (D-9).
  @Test
  void theDescriptionAndMetadataOptionsApply() {
    Transaction original =
        as(() ->
            transactions.record(
                withMeta(
                    TransactionServiceIT.txn("100", src, dst).allowOverdraft().build(),
                    Map.of("type", "deposit", "order", "o-1"))));

    Transaction refund =
        as(() ->
            refunds.refund(
                new RefundRequest(
                    original.transactionId(),
                    true,
                    "refund for ticket #4821",
                    Map.of("type", "refund", "inflight", true, "QUEUED_PARENT_TRANSACTION", "x"),
                    false)));

    assertThat(refund.description()).isEqualTo("refund for ticket #4821");
    assertThat(refund.metaData())
        .containsEntry("type", "refund")
        .containsEntry("order", "o-1")
        .containsEntry("allow_overdraft", true)
        .doesNotContainKey("inflight")
        .doesNotContainKey("QUEUED_PARENT_TRANSACTION");
    assertThat(refund.status()).isEqualTo(TransactionStatus.APPLIED);
  }

  // 10 §4 "refund of a split" (TestRefundStillRefundsSplitLegs,
  // TestRefundParentCompletesAfterOneSplitLegRefunded): every leg is refunded, one already
  // refunded is skipped, and once nothing is left the parent is TXN_ALREADY_REFUNDED.
  @Test
  void refundingASplitRefundsEveryLegAndSkipsLegsAlreadyRefunded() {
    String a = balance();
    String b = balance();
    SplitTransaction split =
        as(() ->
            splits.record(
                new NewSplitTransaction(
                    TransactionServiceIT.txn("30", src, "").allowOverdraft().build(),
                    List.of(),
                    List.of(
                        new Distribution(a, "50%", "", ""), new Distribution(b, "left", "", "")))));
    String parentId = split.transaction().transactionId();
    String legA = split.destinations().getFirst().transactionId();
    refundNow(legA);

    Transaction refund = refundNow(parentId);

    assertThat(refund.source()).isEqualTo(b);
    assertThat(refund.destination()).isEqualTo(src);
    assertThat(get(src).balance()).isZero();
    assertThat(get(a).balance()).isZero();
    assertThat(get(b).balance()).isZero();
    assertCode(
        () -> refundNow(parentId),
        ErrorCode.TXN_ALREADY_REFUNDED,
        "transaction " + parentId + " has already been refunded");
    assertThat(get(src).balance()).isZero();
  }

  // TestRefundParentCompletesAfterOneSplitLegRefundedQueued: a queued split is refunded through
  // its legs' queue copies; a leg the worker never applied is skipped.
  @Test
  void refundingAQueuedSplitRefundsTheAppliedLegCopies() {
    String a = balance();
    String b = balance();
    SplitTransaction split =
        as(() ->
            splits.record(
                new NewSplitTransaction(
                    TransactionServiceIT.txn("30", src, "")
                        .allowOverdraft()
                        .skipQueue(false)
                        .build(),
                    List.of(),
                    List.of(
                        new Distribution(a, "50%", "", ""), new Distribution(b, "left", "", "")))));
    String legA = split.destinations().getFirst().transactionId();
    String legB = split.destinations().get(1).transactionId();
    TaskOutcome appliedA = processor.process(taskFor(legA));
    rejecter.reject(taskFor(legB), "insufficient funds", "insufficient_funds");

    Transaction refund = refundNow(split.transaction().transactionId());

    assertThat(refund.parentTransaction())
        .isEqualTo(Objects.requireNonNull(appliedA.queueCopy()).transactionId());
    assertThat(get(src).balance()).isZero();
    assertThat(get(a).balance()).isZero();
  }

  // 03 §8, CG-4: a refund of a still-QUEUED transaction is accepted, queued on the original's
  // source partition behind it, waits while the original is pending, and is applied after it.
  @Test
  void aRefundOfAQueuedTransactionWaitsBehindIt() {
    Transaction original = queue("100", src, dst);

    Transaction refund = refundNow(original.transactionId());

    assertThat(refund.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(refund.reference()).isEqualTo(original.transactionId() + "_refund");
    assertThat(refund.source()).isEqualTo(dst);
    assertThat(enqueuedOn(refund.transactionId())).isEqualTo(src);
    TaskOutcome early = process(refund);
    assertThat(early.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(((LedgerException) Objects.requireNonNull(early.failure())).code())
        .isEqualTo(ErrorCode.GEN_CONFLICT);
    assertBalances(0, 0);

    TaskOutcome copy = processor.process(taskFor(original.transactionId()));
    assertBalances(-10_000, 10_000);
    assertThat(process(refund).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertBalances(0, 0);

    // The original and its queue copy are one refund unit (TestRefundQueuedThenRepeatDoesNot
    // MoveBalances).
    assertCode(
        () -> refundNow(original.transactionId()),
        ErrorCode.TXN_ALREADY_REFUNDED,
        "has already been refunded");
    assertCode(
        () -> refundNow(Objects.requireNonNull(copy.queueCopy()).transactionId()),
        ErrorCode.TXN_ALREADY_REFUNDED,
        "has already been refunded");
    assertBalances(0, 0);
  }

  // The refund waiting behind a queued original that is then rejected is rejected too: the money
  // it would move back never moved.
  @Test
  void aRefundBehindARejectedOriginalIsRejected() {
    Transaction original = queue("100", src, dst);
    Transaction refund = refundNow(original.transactionId());
    rejecter.reject(taskFor(original.transactionId()), "insufficient funds", "x");

    TaskOutcome outcome = process(refund);

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(((LedgerException) Objects.requireNonNull(outcome.failure())).code())
        .isEqualTo(ErrorCode.TXN_VALIDATION_ERROR);
    assertBalances(0, 0);
  }

  // After the worker applied the original, its refund is the refund of the queue copy.
  @Test
  void aRefundOfAnAppliedQueuedTransactionRefundsItsQueueCopy() {
    Transaction original = queue("100", src, dst);
    Transaction copy =
        Objects.requireNonNull(processor.process(taskFor(original.transactionId())).queueCopy());

    Transaction refund = refundNow(original.transactionId());

    assertThat(refund.parentTransaction()).isEqualTo(copy.transactionId());
    assertThat(refund.reference()).isEqualTo(copy.transactionId() + "_refund");
    assertBalances(0, 0);
  }

  // Dry runs are previewed by DryRunService (ticket 25); this service refuses one rather than
  // refunding for real.
  @Test
  void aDryRunIsNeverRefundedForReal() {
    Transaction original = pay("100");
    assertThatThrownBy(() ->
            as(() ->
                refunds.refund(
                    new RefundRequest(original.transactionId(), true, null, Map.of(), true))))
        .isInstanceOf(LedgerException.class);
    assertBalances(-10_000, 10_000);
  }

  private Transaction pay(String amount) {
    return as(() ->
        transactions.record(TransactionServiceIT.txn(amount, src, dst).allowOverdraft().build()));
  }

  private Transaction queue(String amount, String from, String to) {
    return as(() ->
        transactions.record(
            TransactionServiceIT.txn(amount, from, to).allowOverdraft().skipQueue(false).build()));
  }

  private Transaction refundNow(String id) {
    return as(() -> refunds.refund(new RefundRequest(id, true, null, Map.of(), false)));
  }

  private TaskOutcome process(Transaction queuedRow) {
    return processor.process(taskFor(queuedRow.transactionId()));
  }

  private TransactionTask taskFor(String parentId) {
    return new TransactionTask(
        tenant, "txn_" + UUID.randomUUID(), parentId, Instant.now(), 0, null);
  }

  private static com.jblink.ledger.service.model.NewTransaction withMeta(
      com.jblink.ledger.service.model.NewTransaction t, Map<String, Object> metaData) {
    return new com.jblink.ledger.service.model.NewTransaction(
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

  private void assertBalances(long source, long destination) {
    assertThat(get(src).balance()).as("source").isEqualTo(BigInteger.valueOf(source));
    assertThat(get(dst).balance()).as("destination").isEqualTo(BigInteger.valueOf(destination));
  }

  private static void assertCode(Runnable call, ErrorCode code, String message) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code))
        .hasMessageContaining(message);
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

  private <T> T as(Supplier<T> call) {
    return TenantContext.callAs(tenant, call::get);
  }

  /** The balance an ENQUEUE event of {@code parentId} is partitioned and ordered by. */
  private static @Nullable String enqueuedOn(String parentId) {
    List<String> rows =
        query(
            "SELECT payload->>'source_balance_id' || '|' || aggregate_id FROM ledger.outbox_events"
                + " WHERE event_type = 'ENQUEUE' AND payload->>'parent_transaction_id' = ?",
            parentId);
    assertThat(rows).hasSize(1);
    String[] parts = rows.getFirst().split("\\|");
    assertThat(parts[0]).isEqualTo(parts[1]);
    return parts[0];
  }

  private static List<String> children(String parentId) {
    return query(
        "SELECT status FROM ledger.transactions WHERE parent_transaction = ? ORDER BY id",
        parentId);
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
