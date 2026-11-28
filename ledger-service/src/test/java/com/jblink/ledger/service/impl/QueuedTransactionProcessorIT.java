package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.SplitTransaction;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The worker's apply step against PostgreSQL (04 §3.3, 03 §2, §4, CG-2): a task names a QUEUED
 * parent, and processing it writes the queue copy under the sync engine's lock-and-version path.
 * Ports Jblink {@code cmd/workers_lifecycle_test.go} ({@code TestProcessTransaction_*}) at the
 * service seam; a recording ENQUEUE dispatcher captures the tasks instead of Redis.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, QueuedTransactionProcessorIT.Dispatcher.class})
class QueuedTransactionProcessorIT {

  @Autowired QueuedTransactionProcessor processor;
  @Autowired TransactionService transactions;
  @Autowired SplitTransactionService splits;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RecordingDispatcher dispatcher;

  @TestConfiguration(proxyBeanMethods = false)
  static class Dispatcher {
    @Bean
    RecordingDispatcher recordingDispatcher() {
      return new RecordingDispatcher();
    }
  }

  static final class RecordingDispatcher implements OutboxDispatcher {
    final List<OutboxEvent> delivered = new CopyOnWriteArrayList<>();

    @Override
    public OutboxEventType type() {
      return OutboxEventType.ENQUEUE;
    }

    @Override
    public void dispatch(OutboxEvent event) {
      delivered.add(event);
    }
  }

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("worker", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // TestProcessTransaction_AppliesQueuedTransaction.
  @Test
  void aTaskAppliesTheQueueCopyAndLeavesTheParentQueued() {
    String src = balance();
    String dst = balance();
    Transaction parent = queue(queued("50", src, dst).allowOverdraft().build());

    TaskOutcome outcome = processor.process(taskFor(parent.transactionId()));

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(outcome.acknowledge()).isTrue();
    Transaction copy = outcome.queueCopy();
    assertThat(copy).isNotNull();
    assertThat(copy.reference()).isEqualTo(parent.reference() + "_q");
    assertThat(copy.parentTransaction()).isEqualTo(parent.transactionId());
    assertThat(copy.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copy.preciseAmount()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(copy.metaData())
        .containsEntry("QUEUED_PARENT_TRANSACTION", parent.transactionId())
        .containsEntry("allow_overdraft", true);
    assertThat(byReference(parent.reference()).status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(get(src).balance()).isEqualTo(BigInteger.valueOf(-5000));
  }

  // TestProcessTransaction_DuplicateReferenceAcks: a redelivered task, and a second task for the
  // same parent under another copy id, are acknowledged with no second balance effect.
  @Test
  void aRedeliveredOrRepublishedTaskIsAcknowledgedWithoutASecondEffect() {
    String src = balance();
    String dst = balance();
    Transaction parent = queue(queued("50", src, dst).allowOverdraft().build());
    TransactionTask task = taskFor(parent.transactionId());
    processor.process(task);

    TaskOutcome again = processor.process(task);
    TaskOutcome republished =
        processor.process(
            new TransactionTask(
                tenant, "txn_other_copy", parent.transactionId(), Instant.now(), 0, null));

    assertThat(again.kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(republished.kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(again.acknowledge()).isTrue();
    assertThat(republished.acknowledge()).isTrue();
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(5000));
  }

  // The processor writes nothing for a failure; the failure policy rejects it
  // (QueuedTransactionRejecterIT, RetryRejectPolicyIT).
  @Test
  void anInsufficientFundsTaskFailsWithoutWritingAnything() {
    String src = balance();
    String dst = balance();
    Transaction parent = queue(queued("75", src, dst).build());

    TaskOutcome outcome = processor.process(taskFor(parent.transactionId()));

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(outcome.acknowledge()).isFalse();
    assertThat(outcome.failure())
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS));
    assertThat(stored(parent.reference() + "_q")).isFalse();
    assertThat(get(dst).balance()).isEqualTo(BigInteger.ZERO);
    assertThat(get(dst).version()).isEqualTo(1);
  }

  @Test
  void aTaskForAnUnknownParentFails() {
    TaskOutcome outcome =
        processor.process(
            new TransactionTask(tenant, "txn_copy", "txn_missing", Instant.now(), 0, null));

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(outcome.failure())
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_NOT_FOUND));
  }

  // 03 §3 step 7: a queued split stores each leg as its own QUEUED row with its own task,
  // partitioned by the leg's source, and each leg gets its own <ref>_<n>_q copy.
  @Test
  void aQueuedSplitQueuesEachLegAndTheWorkerAppliesEachLegsCopy() {
    String a = balance();
    String b = balance();
    String dst = balance();
    String reference = "split_" + System.nanoTime();
    NewTransaction base =
        TransactionServiceIT.txn("100", "", dst)
            .reference(reference)
            .allowOverdraft()
            .skipQueue(false)
            .build();
    SplitTransaction split =
        as(() ->
            splits.record(
                new NewSplitTransaction(
                    base,
                    List.of(
                        new Distribution(a, "60%", "", ""), new Distribution(b, "left", "", "")),
                    List.of())));

    assertThat(split.transaction().status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(split.transaction().skipQueue()).isFalse();
    assertThat(split.sources()).allSatisfy(d -> assertThat(d.transactionId()).startsWith("txn_"));
    assertThat(stored(reference)).isFalse();
    Transaction leg1 = byReference(reference + "_1");
    Transaction leg2 = byReference(reference + "_2");
    assertThat(List.of(leg1, leg2))
        .allSatisfy(leg -> {
          assertThat(leg.status()).isEqualTo(TransactionStatus.QUEUED);
          assertThat(leg.parentTransaction()).isEqualTo(split.transaction().transactionId());
        });
    assertThat(leg1.source()).isEqualTo(a);
    assertThat(leg2.source()).isEqualTo(b);
    assertThat(eventFor(leg1.transactionId()).aggregateId()).isEqualTo(a);
    assertThat(eventFor(leg2.transactionId()).aggregateId()).isEqualTo(b);

    assertThat(processor.process(taskFor(leg1.transactionId())).kind())
        .isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(processor.process(taskFor(leg2.transactionId())).kind())
        .isEqualTo(TaskOutcome.Kind.APPLIED);

    assertThat(byReference(reference + "_1_q").status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(byReference(reference + "_2_q").parentTransaction()).isEqualTo(leg2.transactionId());
    assertThat(get(a).balance()).isEqualTo(BigInteger.valueOf(-6000));
    assertThat(get(b).balance()).isEqualTo(BigInteger.valueOf(-4000));
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(10000));
  }

  // The legs of a queued split commit together: a leg the accept path refuses stores no leg, and
  // a retried split is a duplicate reference on <ref>_1 (only the legs carry references).
  @Test
  void aQueuedSplitStoresAllItsLegsOrNone() {
    String usd = balance();
    String eur =
        as(() ->
                balances.create(
                    new NewBalance(ledger, "EUR", null, 100L, null, false, "FIFO", Map.of())))
            .balanceId();
    String dst = balance();
    String reference = "split_atomic_" + System.nanoTime();
    NewTransaction base =
        TransactionServiceIT.txn("10", "", dst)
            .reference(reference)
            .allowOverdraft()
            .skipQueue(false)
            .build();
    NewSplitTransaction mismatched =
        new NewSplitTransaction(
            base,
            List.of(new Distribution(usd, "50%", "", ""), new Distribution(eur, "left", "", "")),
            List.of());

    assertThatThrownBy(() -> as(() -> splits.record(mismatched)))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_VALIDATION_ERROR));
    assertThat(stored(reference + "_1")).isFalse();

    String other = balance();
    NewSplitTransaction valid =
        new NewSplitTransaction(
            base,
            List.of(new Distribution(usd, "50%", "", ""), new Distribution(other, "left", "", "")),
            List.of());
    as(() -> splits.record(valid));
    assertThat(stored(reference + "_1")).isTrue();
    assertThat(stored(reference + "_2")).isTrue();
    assertThatThrownBy(() -> as(() -> splits.record(valid)))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_DUPLICATE_REFERENCE));
  }

  private TransactionTask taskFor(String parentId) {
    return TransactionTask.fromFields(eventFor(parentId).payload());
  }

  private OutboxEvent eventFor(String parentId) {
    return Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () ->
                dispatcher.delivered.stream()
                    .filter(e -> parentId.equals(e.payload().get("parent_transaction_id")))
                    .findFirst()
                    .orElse(null),
            e -> e != null);
  }

  private static TransactionServiceIT.Builder queued(String amount, String src, String dst) {
    return TransactionServiceIT.txn(amount, src, dst).skipQueue(false);
  }

  private Transaction queue(NewTransaction t) {
    return as(() -> transactions.record(t));
  }

  private Transaction byReference(String reference) {
    return as(() -> queries.getByReference(reference));
  }

  private boolean stored(String reference) {
    try {
      byReference(reference);
      return true;
    } catch (NotFoundException e) {
      return false;
    }
  }

  private Balance get(String id) {
    return as(() -> balances.get(id, false));
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
