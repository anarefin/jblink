package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedAmountsService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.config.QueuedChecksProperties;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.QueuedAmounts;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * D-14 at the service seam (03 §6, §9; TE-4, TE-5; CG-4): the sync funds check subtracts the
 * source's queued debits, the worker does so only under {@code enable-queued-checks} (spied per
 * test), and a balance read can carry its queued sums. Ports Jblink {@code
 * database/transactions_test.go} {@code TestGetQueuedAmounts_Success}, {@code _NoTransactions} and
 * {@code TestQueuedTransactionHasChild} against PostgreSQL.
 *
 * <p>Each task is applied on its own (coalescing off); the same checks inside a coalesced batch are
 * in {@link QueuedCoalescingIT} and {@link CoalescingModesIT}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.transaction.enable-coalescing=false"})
@Import(LedgerContainersConfiguration.class)
class QueuedDebitGuardIT {

  @Autowired TransactionService transactions;
  @Autowired SplitTransactionService splits;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired QueuedTaskReader reader;
  @Autowired QueuedAmountsService queuedAmounts;
  @MockitoSpyBean QueuedChecksProperties queuedChecks;

  String ledger;

  /** A fresh ledger, with {@code ledger.transaction.enable-queued-checks} on or off. */
  private void fixtures(boolean queuedChecks) {
    doReturn(queuedChecks).when(this.queuedChecks).enableQueuedChecks();
    ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
  }

  // TE-4: queued debits of 60 claim the funds, so a sync debit of 50 out of 100 is refused.
  @Test
  void aSyncDebitCannotSpendWhatQueuedDebitsClaim() {
    fixtures(false);
    String src = funded("100");
    String dst = balance();
    queue(txn("40", src, dst).build());
    queue(txn("20", src, dst).build());

    assertThatThrownBy(() -> transactions.record(txn("50", src, dst).sync().build()))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS))
        .hasMessage("insufficient funds in source balance");
    Transaction applied = transactions.record(txn("40", src, dst).sync().build());
    assertThat(applied.preciseAmount()).isEqualTo(BigInteger.valueOf(4000));
  }

  // TE-5: the queued debits accepted first are applied after the sync debit took what was left.
  @Test
  void queuedDebitsAcceptedFirstAreNotStarvedByALaterSyncDebit() {
    fixtures(false);
    String src = funded("100");
    String dst = balance();
    Transaction first = queue(txn("70", src, dst).build());
    Transaction second = queue(txn("30", src, dst).build());

    assertThatThrownBy(() -> transactions.record(txn("1", src, dst).sync().build()))
        .isInstanceOf(LedgerException.class);

    assertThat(process(first).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(process(second).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(balances.get(src, false).balance()).isZero();
  }

  // An overdraft limit is measured after the queued debits; unlimited overdraft ignores them.
  @Test
  void overdraftRulesApplyAfterTheQueuedDebits() {
    fixtures(false);
    String src = funded("100");
    String dst = balance();
    queue(txn("100", src, dst).build());

    assertThatThrownBy(() -> transactions.record(txn("11", src, dst).sync().limit("10").build()))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS))
        .hasMessage("transaction exceeds overdraft limit");
    transactions.record(txn("10", src, dst).sync().limit("10").build());
    transactions.record(txn("1000", src, dst).sync().allowOverdraft().build());
  }

  // Off by default, the worker keeps Jblink's check: other queued debits are not subtracted.
  @Test
  void withoutQueuedChecksTheWorkerIgnoresOtherQueuedDebits() {
    fixtures(false);
    String src = funded("100");
    String dst = balance();
    queue(txn("100", src, dst).build());
    Transaction later = queue(txn("100", src, dst).build());

    assertThat(process(later).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
  }

  // enable-queued-checks: the worker subtracts the other pending queued debits
  // (Jblink's semantics, later ones included), never the parent it is applying.
  @Test
  void withQueuedChecksTheWorkerSubtractsOtherQueuedDebitsButNotItsOwnParent() {
    fixtures(true);
    String src = funded("100");
    String dst = balance();
    queue(txn("60", src, dst).build());
    Transaction second = queue(txn("60", src, dst).build());

    TaskOutcome refused = process(second);
    assertThat(refused.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    assertThat(refused.failure())
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS));

    String alone = funded("100");
    Transaction all = queue(txn("100", alone, dst).build());
    assertThat(process(all).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
  }

  // TestGetQueuedAmounts_Success: pending queued debits and credits, excluding processed parents,
  // queued splits counted by their legs, and applied rows never counted.
  @Test
  void queuedAmountsSumThePendingQueuedRows() {
    fixtures(false);
    String b = funded("100");
    String other = funded("100");
    String third = balance();
    Transaction done = queue(txn("5", b, third).build());
    queue(txn("10", b, third).build());
    queue(txn("7", other, b).build());
    transactions.record(txn("3", other, b).sync().build());
    String reference = "split_" + UUID.randomUUID();
    splits.record(
        new NewSplitTransaction(
            txn("20", b, "").reference(reference).build(),
            List.of(),
            List.of(
                new Distribution(third, "50%", "", ""), new Distribution(other, "left", "", ""))));
    assertThat(process(done).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    QueuedAmounts amounts = queuedAmounts.queuedAmounts(b);

    assertThat(amounts.queuedDebitBalance()).isEqualTo(BigInteger.valueOf(1000 + 2000));
    assertThat(amounts.queuedCreditBalance()).isEqualTo(BigInteger.valueOf(700));
  }

  // TestGetQueuedAmounts_NoTransactions.
  @Test
  void queuedAmountsAreZeroWithoutQueuedRows() {
    fixtures(false);
    String b = balance();

    QueuedAmounts amounts = queuedAmounts.queuedAmounts(b);

    assertThat(amounts.queuedDebitBalance()).isZero();
    assertThat(amounts.queuedCreditBalance()).isZero();
  }

  // TestQueuedTransactionHasChild (exists=false, exists=true).
  @Test
  void aQueuedParentHasAChildOnceItsCopyIsWritten() {
    fixtures(false);
    String src = funded("10");
    Transaction parent = queue(txn("5", src, balance()).build());

    assertThat(reader.load(parent.transactionId()).orElseThrow().processed()).isFalse();
    process(parent);
    assertThat(reader.load(parent.transactionId()).orElseThrow().processed()).isTrue();
  }

  private TaskOutcome process(Transaction parent) {
    return processor.process(
        new TransactionTask(
            "txn_" + UUID.randomUUID(), parent.transactionId(), Instant.now(), 0, null));
  }

  private Transaction queue(NewTransaction t) {
    return transactions.record(t);
  }

  private String funded(String amount) {
    String id = balance();
    transactions.record(txn(amount, "@World", id).sync().allowOverdraft().build());
    return id;
  }

  private String balance() {
    return balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
  }

  private static Builder txn(String amount, String source, String destination) {
    return new Builder(amount, source, destination);
  }

  /** A USD transfer at precision 100, queued unless {@link #sync()}. */
  private static final class Builder {
    private final String amount;
    private final String source;
    private final String destination;
    private String reference = "ref_" + UUID.randomUUID();
    private boolean skipQueue;
    private boolean allowOverdraft;
    private BigDecimal limit = BigDecimal.ZERO;

    Builder(String amount, String source, String destination) {
      this.amount = amount;
      this.source = source;
      this.destination = destination;
    }

    Builder sync() {
      skipQueue = true;
      return this;
    }

    Builder allowOverdraft() {
      allowOverdraft = true;
      return this;
    }

    Builder limit(String value) {
      limit = new BigDecimal(value);
      return this;
    }

    Builder reference(String value) {
      reference = value;
      return this;
    }

    NewTransaction build() {
      return new NewTransaction(
          new BigDecimal(amount),
          null,
          100,
          reference,
          "guard",
          "USD",
          source,
          destination,
          allowOverdraft,
          limit,
          false,
          false,
          skipQueue,
          null,
          null,
          null,
          null,
          Map.of());
    }
  }
}
