package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.IsolatedDatabase;
import com.jblink.ledger.testsupport.MutableClock;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Stuck-transaction recovery against PostgreSQL (04 §6; Jblink {@code queue_recovery_test.go},
 * {@code queue_recovery_zero_amount_test.go}) and the pending enqueue quota (07 §3). Recovery
 * covers the whole ledger, so each test runs against a database of its own. No worker runs, so
 * accepted transactions stay QUEUED until recovery replays them; the clock is moved past the
 * threshold instead of backdating rows.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.admission.max-pending=2"})
@Import({IsolatedDatabase.class, QueueRecoveryIT.Clocks.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class QueueRecoveryIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }
  }

  @Autowired QueuedTransactionRecovery recovery;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MutableClock clock;
  @Autowired com.jblink.ledger.service.RefundService refunds;

  String ledger;

  @BeforeEach
  void setUp() {
    clock.set(Instant.now());
    ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
  }

  // TestRecoverQueuedTransactions (service half): a QUEUED row older than the threshold is
  // replayed through the worker executor; its <ref>_q copy is APPLIED, the parent stays QUEUED and
  // records the attempt; a second run finds nothing.
  @Test
  void aStuckQueuedTransactionIsReplayedOnceAndRecordsTheAttempt() {
    String src = balance();
    String dst = balance();
    Transaction parent = transactions.record(queued("50", src, dst, true, null));
    assertThat(recovery.recover(Duration.ofMinutes(5)).examined()).isZero();

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = recovery.recover(Duration.ofMinutes(5));

    assertThat(run.recovered()).isEqualTo(1);
    assertThat(run.failed()).isZero();
    assertThat(run.trigger()).isEqualTo(RecoveryRun.MANUAL);
    Transaction copy = queries.getByReference(parent.reference() + "_q");
    assertThat(copy.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copy.parentTransaction()).isEqualTo(parent.transactionId());
    Transaction stored = queries.get(parent.transactionId());
    assertThat(stored.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(stored.metaData())
        .containsEntry("recovery_attempts", 1)
        .containsEntry("recovery_status", "recovered")
        .containsKey("recovery_last_attempt");
    assertThat(balances.get(dst, false).balance()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(recovery.recover(Duration.ofMinutes(5)).examined()).isZero();
  }

  // One "processed" rule (a terminal child exists): a stuck parent whose only child is not
  // terminal, here a refund still QUEUED behind it (ticket 22), is still recovered.
  @Test
  void aStuckParentWithOnlyANonTerminalChildIsStillRecovered() {
    String src = balance();
    String dst = balance();
    Transaction parent = transactions.record(queued("50", src, dst, true, null));
    Transaction refund =
        refunds.refund(com.jblink.ledger.service.model.RefundRequest.of(parent.transactionId()));
    assertThat(refund.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(refund.parentTransaction()).isEqualTo(parent.transactionId());
    clock.advance(Duration.ofMinutes(10));

    RecoveryRun run = recovery.recover(Duration.ofMinutes(5));

    assertThat(run.recovered()).isGreaterThanOrEqualTo(1);
    Transaction copy = queries.getByReference(parent.reference() + "_q");
    assertThat(copy.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copy.parentTransaction()).isEqualTo(parent.transactionId());
  }

  // TestRecoverZeroAmountQueuedTransactionWritesRejectedChild
  @Test
  void testRecoverZeroAmountQueuedTransactionWritesRejectedChild() {
    String src = balance();
    String dst = balance();
    String parentId = "txn_" + UUID.randomUUID();
    insertQueued(parentId, src, dst, Instant.now().minus(Duration.ofHours(3)));

    RecoveryRun run = recovery.recoverScheduled();

    assertThat(run.trigger()).isEqualTo(RecoveryRun.SCHEDULED);
    List<String[]> children = children(parentId);
    assertThat(children).hasSize(1);
    assertThat(children.getFirst()[0]).isEqualTo("REJECTED");
    assertThat(children.getFirst()[1]).isEqualTo("0");
    assertThat(children.getFirst()[2]).contains("zero amount");
    RecoveryRun again = recovery.recoverScheduled();
    assertThat(children(parentId)).hasSize(1);
    assertThat(again.examined()).isLessThanOrEqualTo(run.examined() - 1);
  }

  // TestProcessStuckTransaction_RejectsWhenOverdraftLimitExceeded, end to end: the limit is
  // exceeded on replay, so the parent gets a REJECTED copy instead of staying QUEUED.
  @Test
  void aReplayOverItsOverdraftLimitIsRejected() {
    String src = balance();
    String dst = balance();
    Transaction parent = transactions.record(queued("50", src, dst, true, new BigDecimal("10")));
    clock.advance(Duration.ofMinutes(10));

    RecoveryRun run = recovery.recover(Duration.ofMinutes(5));

    assertThat(run.rejected()).isEqualTo(1);
    Transaction copy = queries.getByReference(parent.reference() + "_q");
    assertThat(copy.status()).isEqualTo(TransactionStatus.REJECTED);
    assertThat(copy.metaData())
        .containsEntry("jblink_rejection_reason", "transaction exceeds overdraft limit");
    assertThat(balances.get(src, false).balance()).isZero();
  }

  // Insufficient funds is not a recovery rejection (Jblink): the parent stays QUEUED and counts the
  // attempt, and is rejected once the attempts run out.
  @Test
  void aFailingReplayStaysQueuedUntilItsAttemptsRunOut() {
    String src = balance();
    String dst = balance();
    Transaction parent = transactions.record(queued("50", src, dst, false, null));
    clock.advance(Duration.ofMinutes(10));

    for (int attempt = 1; attempt <= 3; attempt++) {
      RecoveryRun run = recovery.recover(Duration.ofMinutes(5));
      assertThat(run.failed()).isEqualTo(1);
      assertThat(queries.get(parent.transactionId()).metaData())
          .containsEntry("recovery_attempts", attempt)
          .containsEntry("recovery_status", "failed");
    }
    RecoveryRun last = recovery.recover(Duration.ofMinutes(5));

    assertThat(last.rejected()).isEqualTo(1);
    assertThat(queries.getByReference(parent.reference() + "_q").metaData())
        .containsEntry("jblink_rejection_reason", "exceeded max queued recovery attempts");
  }

  // TestQueueTransaction_RejectsZeroAmount: a zero amount is refused before anything is queued.
  @Test
  void testQueueTransaction_RejectsZeroAmount() {
    String src = balance();
    String dst = balance();
    NewTransaction zero = queued("0", src, dst, true, null);

    assertThatThrownBy(() -> transactions.record(zero))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TXN_INVALID_AMOUNT);
              assertThat(e.getMessage()).contains("must be positive");
            });
    assertThat(count(zero.reference())).isZero();
  }

  // 07 §3: at the pending quota a queued request is refused with QUEUE_BACKPRESSURE and nothing is
  // written.
  @Test
  void atThePendingQuotaAQueuedRequestIsRefused() {
    String src = balance();
    String dst = balance();
    transactions.record(queued("1", src, dst, true, null));
    transactions.record(queued("1", src, dst, true, null));
    NewTransaction third = queued("1", src, dst, true, null);

    assertThatThrownBy(() -> transactions.record(third))
        .isInstanceOfSatisfying(
            ServiceUnavailableException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE));
    assertThat(count(third.reference())).isZero();
  }

  private static NewTransaction queued(
      String amount,
      String src,
      String dst,
      boolean allowOverdraft,
      @org.jspecify.annotations.Nullable BigDecimal overdraftLimit) {
    return new NewTransaction(
        new BigDecimal(amount),
        null,
        100,
        "ref_" + UUID.randomUUID(),
        "recovery",
        "USD",
        src,
        dst,
        allowOverdraft || overdraftLimit != null,
        overdraftLimit == null ? BigDecimal.ZERO : overdraftLimit,
        false,
        false,
        false,
        null,
        null,
        null,
        null,
        Map.of());
  }

  private void insertQueued(String id, String src, String dst, Instant createdAt) {
    String sql =
        "INSERT INTO ledger.transactions (transaction_id, reference, amount,"
            + " precise_amount, precision, currency, description, source, destination, status,"
            + " created_at, effective_date, meta_data) VALUES (?, ?, 0, 0, 100, 'USD',"
            + " 'StarBank shadow mirror (trade)', ?, ?, 'QUEUED', ?, ?,"
            + " '{\"recovery_attempts\": 3}')";
    try (Connection c = IsolatedDatabase.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, id);
      ps.setString(2, "starbank_dust_" + UUID.randomUUID());
      ps.setString(3, src);
      ps.setString(4, dst);
      ps.setTimestamp(5, Timestamp.from(createdAt));
      ps.setTimestamp(6, Timestamp.from(createdAt));
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private List<String[]> children(String parentId) {
    String sql =
        "SELECT status, precise_amount::text, meta_data::text FROM ledger.transactions"
            + " WHERE parent_transaction = ?";
    try (Connection c = IsolatedDatabase.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, parentId);
      List<String[]> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(new String[] {rs.getString(1), rs.getString(2), rs.getString(3)});
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private int count(String reference) {
    try (Connection c = IsolatedDatabase.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM ledger.transactions WHERE reference = ?")) {
      ps.setString(1, reference);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String balance() {
    return newBalance(ledger);
  }

  private String newBalance(String ledgerId) {
    return balances.create(new NewBalance(ledgerId, "USD", 100L, null, Map.of())).balanceId();
  }
}
