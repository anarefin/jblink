package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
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
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * Stuck-transaction recovery against PostgreSQL (04 §6; Jblink {@code queue_recovery_test.go},
 * {@code queue_recovery_zero_amount_test.go}) and the tenant enqueue quota (07 §3). No worker runs,
 * so accepted transactions stay QUEUED until recovery replays them; the clock is moved past the
 * threshold instead of backdating rows.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tenancy.max-pending-per-tenant=2"
    })
@Import({LedgerContainersConfiguration.class, QueueRecoveryIT.Clocks.class})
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
  @Autowired TenantService tenants;
  @Autowired MutableClock clock;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    clock.set(Instant.now());
    tenant = tenants.create(NewTenant.named("recovery", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // TestRecoverQueuedTransactions (service half): a QUEUED row older than the threshold is
  // replayed through the worker executor; its <ref>_q copy is APPLIED, the parent stays QUEUED and
  // records the attempt; a second run finds nothing.
  @Test
  void aStuckQueuedTransactionIsReplayedOnceAndRecordsTheAttempt() {
    String src = balance();
    String dst = balance();
    Transaction parent = as(() -> transactions.record(queued("50", src, dst, true, null)));
    assertThat(as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5))).examined()).isZero();

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    assertThat(run.recovered()).isEqualTo(1);
    assertThat(run.failed()).isZero();
    assertThat(run.trigger()).isEqualTo(RecoveryRun.MANUAL);
    Transaction copy = as(() -> queries.getByReference(parent.reference() + "_q"));
    assertThat(copy.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copy.parentTransaction()).isEqualTo(parent.transactionId());
    Transaction stored = as(() -> queries.get(parent.transactionId()));
    assertThat(stored.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(stored.metaData())
        .containsEntry("recovery_attempts", 1)
        .containsEntry("recovery_status", "recovered")
        .containsKey("recovery_last_attempt");
    assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5))).examined()).isZero();
  }

  // TestRecoverZeroAmountQueuedTransactionWritesRejectedChild
  @Test
  void testRecoverZeroAmountQueuedTransactionWritesRejectedChild() {
    String src = balance();
    String dst = balance();
    String parentId = "txn_" + UUID.randomUUID();
    insertQueued(parentId, src, dst, Instant.now().minus(Duration.ofHours(3)));

    RecoveryRun run = recovery.recoverAllTenants();

    assertThat(run.trigger()).isEqualTo(RecoveryRun.SCHEDULED);
    List<String[]> children = children(parentId);
    assertThat(children).hasSize(1);
    assertThat(children.getFirst()[0]).isEqualTo("REJECTED");
    assertThat(children.getFirst()[1]).isEqualTo("0");
    assertThat(children.getFirst()[2]).contains("zero amount");
    RecoveryRun again = recovery.recoverAllTenants();
    assertThat(children(parentId)).hasSize(1);
    assertThat(again.examined()).isLessThanOrEqualTo(run.examined() - 1);
  }

  // TestProcessStuckTransaction_RejectsWhenOverdraftLimitExceeded, end to end: the limit is
  // exceeded on replay, so the parent gets a REJECTED copy instead of staying QUEUED.
  @Test
  void aReplayOverItsOverdraftLimitIsRejected() {
    String src = balance();
    String dst = balance();
    Transaction parent =
        as(() -> transactions.record(queued("50", src, dst, true, new BigDecimal("10"))));
    clock.advance(Duration.ofMinutes(10));

    RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    assertThat(run.rejected()).isEqualTo(1);
    Transaction copy = as(() -> queries.getByReference(parent.reference() + "_q"));
    assertThat(copy.status()).isEqualTo(TransactionStatus.REJECTED);
    assertThat(copy.metaData())
        .containsEntry("jblink_rejection_reason", "transaction exceeds overdraft limit");
    assertThat(as(() -> balances.get(src, false)).balance()).isZero();
  }

  // Insufficient funds is not a recovery rejection (Jblink): the parent stays QUEUED and counts the
  // attempt, and is rejected once the attempts run out.
  @Test
  void aFailingReplayStaysQueuedUntilItsAttemptsRunOut() {
    String src = balance();
    String dst = balance();
    Transaction parent = as(() -> transactions.record(queued("50", src, dst, false, null)));
    clock.advance(Duration.ofMinutes(10));

    for (int attempt = 1; attempt <= 3; attempt++) {
      RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));
      assertThat(run.failed()).isEqualTo(1);
      assertThat(as(() -> queries.get(parent.transactionId())).metaData())
          .containsEntry("recovery_attempts", attempt)
          .containsEntry("recovery_status", "failed");
    }
    RecoveryRun last = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    assertThat(last.rejected()).isEqualTo(1);
    assertThat(as(() -> queries.getByReference(parent.reference() + "_q")).metaData())
        .containsEntry("jblink_rejection_reason", "exceeded max queued recovery attempts");
  }

  // TestQueueTransaction_RejectsZeroAmount: a zero amount is refused before anything is queued.
  @Test
  void testQueueTransaction_RejectsZeroAmount() {
    String src = balance();
    String dst = balance();
    NewTransaction zero = queued("0", src, dst, true, null);

    assertThatThrownBy(() -> as(() -> transactions.record(zero)))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TXN_INVALID_AMOUNT);
              assertThat(e.getMessage()).contains("must be positive");
            });
    assertThat(count(zero.reference())).isZero();
  }

  // 07 §3: a tenant at its pending quota is refused with QUEUE_BACKPRESSURE and nothing is
  // written; another tenant still queues.
  @Test
  void aTenantAtItsPendingQuotaIsRefusedAndOthersAreNot() {
    String src = balance();
    String dst = balance();
    as(() -> transactions.record(queued("1", src, dst, true, null)));
    as(() -> transactions.record(queued("1", src, dst, true, null)));
    NewTransaction third = queued("1", src, dst, true, null);

    assertThatThrownBy(() -> as(() -> transactions.record(third)))
        .isInstanceOfSatisfying(
            ServiceUnavailableException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE));
    assertThat(count(third.reference())).isZero();

    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    Transaction accepted =
        TenantContext.callAs(
            other,
            () -> {
              String otherLedger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
              String a = newBalance(otherLedger);
              String b = newBalance(otherLedger);
              return transactions.record(queued("1", a, b, true, null));
            });
    assertThat(accepted.status()).isEqualTo(TransactionStatus.QUEUED);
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
        "INSERT INTO ledger.transactions (tenant_id, transaction_id, reference, amount,"
            + " precise_amount, precision, currency, description, source, destination, status,"
            + " created_at, effective_date, meta_data) VALUES (?, ?, ?, 0, 0, 100, 'USD',"
            + " 'StarBank shadow mirror (trade)', ?, ?, 'QUEUED', ?, ?,"
            + " '{\"recovery_attempts\": 3}')";
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, tenant);
      ps.setString(2, id);
      ps.setString(3, "starbank_dust_" + UUID.randomUUID());
      ps.setString(4, src);
      ps.setString(5, dst);
      ps.setTimestamp(6, Timestamp.from(createdAt));
      ps.setTimestamp(7, Timestamp.from(createdAt));
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private List<String[]> children(String parentId) {
    String sql =
        "SELECT status, precise_amount::text, meta_data::text FROM ledger.transactions"
            + " WHERE parent_transaction = ?";
    try (Connection c = LedgerContainers.superuserConnection();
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
    try (Connection c = LedgerContainers.superuserConnection();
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
    return as(() -> newBalance(ledger));
  }

  private String newBalance(String ledgerId) {
    return balances
        .create(new NewBalance(ledgerId, "USD", null, 100L, null, false, "FIFO", Map.of()))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
