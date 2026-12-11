package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.FundsCheck;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Jledger 07 (Q7, D-107): when the application's own checks are wrong, Postgres still refuses the
 * write, and the caller sees the ordinary insufficient-funds error rather than a 500. A stream
 * message delivered again is skipped through its processed-message key.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, PostgresFinalGuardIT.Dispatcher.class})
class PostgresFinalGuardIT {

  @Autowired TransactionService transactions;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RecordingDispatcher dispatcher;

  @MockitoSpyBean BalanceRepository balanceRows;
  @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;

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
    tenant = tenants.create(NewTenant.named("final-guard", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @AfterEach
  void unspy() {
    reset(balanceRows);
  }

  // The app's funds check is fooled (the loaded balance claims far more than it holds); the
  // database floor still refuses the debit, and the error is the usual insufficient funds.
  @Test
  void aDebitThatSlipsPastTheAppCheckIsRefusedByPostgresAsInsufficientFunds() {
    String src = balance();
    String dst = balance();
    fund(src, "10");
    lieAboutTheBalanceOf(src);

    assertThatThrownBy(() -> record(TransactionServiceIT.txn("50", src, dst).build()))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS))
        .hasMessage(FundsCheck.INSUFFICIENT_FUNDS);
    reset(balanceRows);
    assertThat(get(src).balance()).isEqualTo(BigInteger.valueOf(1000));
    assertThat(get(dst).balance()).isZero();
  }

  @Test
  void anOverdraftLimitIsEnforcedByPostgresToo() {
    String src = balance();
    String dst = balance();
    lieAboutTheBalanceOf(src);
    NewTransaction overLimit =
        withOverdraftLimit(TransactionServiceIT.txn("30", src, dst).build(), "20");

    assertThatThrownBy(() -> record(overLimit))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS))
        .hasMessage(FundsCheck.OVERDRAFT_LIMIT_EXCEEDED);
    reset(balanceRows);

    // Within the limit, the declared floor lets the write through.
    record(withOverdraftLimit(TransactionServiceIT.txn("20", src, dst).build(), "20"));
    assertThat(get(src).balance()).isEqualTo(BigInteger.valueOf(-2000));
  }

  // A stream message delivered twice moves the balances once; the key is recorded with the posting.
  @Test
  void aRedeliveredStreamMessageIsSkippedWithoutChangingState() {
    String src = balance();
    String dst = balance();
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("50", src, dst)
                    .allowOverdraft()
                    .skipQueue(false)
                    .build()));
    TransactionTask task = taskFor(parent.transactionId());

    TaskOutcome first = processor.process(task);
    Balance afterFirst = get(dst);
    TaskOutcome second = processor.process(task);

    assertThat(first.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    assertThat(second.kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(second.acknowledge()).isTrue();
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(get(dst).version()).isEqualTo(afterFirst.version());
    assertThat(processedKeys(parent.transactionId())).isEqualTo(1);
  }

  // The key alone skips a message whose posting already committed, even when no other check
  // (terminal child, copy reference) would catch it.
  @Test
  void aMessageWhoseKeyIsAlreadyRecordedIsSkippedByTheKeyAlone() throws SQLException {
    String src = balance();
    String dst = balance();
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("50", src, dst)
                    .allowOverdraft()
                    .skipQueue(false)
                    .build()));
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.processed_messages (tenant_id, message_key, transaction_id)"
                    + " VALUES (?, ?, 'txn_elsewhere')")) {
      ps.setString(1, tenant);
      ps.setString(2, parent.transactionId());
      ps.executeUpdate();
    }

    TaskOutcome outcome = processor.process(taskFor(parent.transactionId()));

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(get(dst).balance()).isZero();
    assertThat(get(dst).version()).isEqualTo(1);
  }

  /** Makes every load of {@code id} report a huge balance, so the app's funds check passes. */
  private void lieAboutTheBalanceOf(String id) {
    doAnswer(
            call -> {
              Optional<BalanceEntity> real =
                  entityManager
                      .createQuery(
                          "SELECT b FROM BalanceEntity b WHERE b.balanceId = :id",
                          BalanceEntity.class)
                      .setParameter("id", call.getArgument(0))
                      .getResultStream()
                      .findFirst();
              if (!id.equals(call.getArgument(0)) || real.isEmpty()) {
                return real;
              }
              BalanceEntity liar = spy(real.get());
              when(liar.getBalance()).thenReturn(BigInteger.TEN.pow(12));
              return Optional.of(liar);
            })
        .when(balanceRows)
        .findByBalanceId(anyString());
  }

  private static NewTransaction withOverdraftLimit(NewTransaction t, String limit) {
    return new NewTransaction(
        t.amount(),
        t.preciseAmount(),
        t.precision(),
        t.reference(),
        t.description(),
        t.currency(),
        t.source(),
        t.destination(),
        false,
        new java.math.BigDecimal(limit),
        t.inflight(),
        t.atomic(),
        t.skipQueue(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        t.metaData());
  }

  private TransactionTask taskFor(String parentId) {
    OutboxEvent event =
        Awaitility.await()
            .atMost(Duration.ofSeconds(10))
            .until(
                () ->
                    dispatcher.delivered.stream()
                        .filter(e -> parentId.equals(e.payload().get("parent_transaction_id")))
                        .findFirst()
                        .orElse(null),
                e -> e != null);
    return TransactionTask.fromFields(event.payload());
  }

  private long processedKeys(String key) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.processed_messages"
                    + " WHERE tenant_id = ? AND message_key = ?")) {
      ps.setString(1, tenant);
      ps.setString(2, key);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private Transaction record(NewTransaction t) {
    return as(() -> transactions.record(t));
  }

  private void fund(String id, String amount) {
    record(TransactionServiceIT.txn(amount, "@World", id).allowOverdraft().build());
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
