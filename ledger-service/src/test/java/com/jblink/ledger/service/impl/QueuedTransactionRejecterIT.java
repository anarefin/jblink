package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
 * Rejection of a queued transaction (03 §14, 04 §3.4; Jblink {@code RejectTransaction}): one DB
 * transaction inserts the REJECTED queue copy {@code <ref>_q} carrying {@code
 * meta_data.jblink_rejection_reason} and the {@code WEBHOOK transaction.rejected} outbox row, and
 * neither balance changes.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, QueuedTransactionRejecterIT.Fixtures.class})
class QueuedTransactionRejecterIT {

  @Autowired QueuedTransactionRejecter rejecter;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RecordingDispatcher dispatcher;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Fixtures {
    @Bean
    RecordingDispatcher recordingDispatcher() {
      return new RecordingDispatcher();
    }

    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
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
    tenant = tenants.create(NewTenant.named("rejecter", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // TestProcessTransaction_InsufficientFundsRejects and the rejection half of
  // TestRejectTransaction_QueuesPostTransactionHook: the REJECTED copy carries the reason, its
  // transaction.rejected event is queued with it, and the destination is not credited.
  @Test
  void aRejectedTaskWritesTheRejectedCopyAndItsWebhookAndLeavesBothBalancesUnchanged() {
    String src = balance();
    String dst = balance();
    Transaction parent = queue("75", src, dst);
    TransactionTask task = taskFor(parent.transactionId());
    TaskOutcome failed = processor.process(task);
    assertThat(failed.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    String reason = failed.failure().getMessage();

    RejectionOutcome outcome = rejecter.reject(task, reason, "insufficient_funds");

    assertThat(outcome.kind()).isEqualTo(RejectionOutcome.Kind.REJECTED);
    Transaction copy = as(() -> queries.getByReference(parent.reference() + "_q"));
    assertThat(copy.transactionId()).isEqualTo(task.transactionId());
    assertThat(copy.status()).isEqualTo(TransactionStatus.REJECTED);
    assertThat(copy.parentTransaction()).isEqualTo(parent.transactionId());
    assertThat(copy.preciseAmount()).isEqualTo(BigInteger.valueOf(7500));
    assertThat(copy.metaData())
        .containsEntry("jblink_rejection_reason", "insufficient funds in source balance");
    assertThat(as(() -> queries.getByReference(parent.reference())).status())
        .isEqualTo(TransactionStatus.QUEUED);
    for (String id : List.of(src, dst)) {
      Balance b = get(id);
      assertThat(b.balance()).isZero();
      assertThat(b.debitBalance()).isZero();
      assertThat(b.creditBalance()).isZero();
      assertThat(b.version()).isEqualTo(1);
    }
    assertThat(webhooks(copy.transactionId()))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("aggregate_type")).isEqualTo("transaction");
          assertThat(row.get("payload")).contains("\"event\": \"transaction.rejected\"");
          assertThat(row.get("payload"))
              .contains("\"transaction_id\": \"" + copy.transactionId() + "\"");
          assertThat(row.get("status")).isEqualTo("pending");
        });
    assertThat(
            meters
                .find(TransactionServiceImpl.REJECTED_METRIC)
                .tag("reason", "insufficient_funds")
                .counter())
        .isNotNull();
    assertThat(processor.process(task).kind()).isEqualTo(TaskOutcome.Kind.ALREADY_PROCESSED);
  }

  // CG-2: a second rejection, or one after the copy was applied, writes nothing.
  @Test
  void aTaskAlreadySettledIsNotRejectedAgain() {
    String src = balance();
    String dst = balance();
    Transaction parent = queue("75", src, dst);
    TransactionTask task = taskFor(parent.transactionId());
    rejecter.reject(task, "insufficient funds in source balance", "insufficient_funds");

    RejectionOutcome again = rejecter.reject(task, "again", "other");
    RejectionOutcome otherCopy =
        rejecter.reject(
            new TransactionTask(
                tenant, "txn_other_copy", parent.transactionId(), Instant.now(), 0, null),
            "again",
            "other");

    assertThat(again.kind()).isEqualTo(RejectionOutcome.Kind.ALREADY_PROCESSED);
    assertThat(otherCopy.kind()).isEqualTo(RejectionOutcome.Kind.ALREADY_PROCESSED);
    assertThat(webhooks(task.transactionId())).hasSize(1);
  }

  @Test
  void aTaskWithoutAQueuedParentCannotBeRejected() {
    RejectionOutcome outcome =
        rejecter.reject(
            new TransactionTask(tenant, "txn_copy", "txn_missing", Instant.now(), 0, null),
            "x",
            "other");

    assertThat(outcome.kind()).isEqualTo(RejectionOutcome.Kind.NOT_REJECTABLE);
  }

  private List<Map<String, String>> webhooks(String transactionId) {
    String sql =
        "SELECT aggregate_type, payload::text, status FROM ledger.outbox_events"
            + " WHERE tenant_id = ? AND event_type = 'WEBHOOK' AND aggregate_id = ?";
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, tenant);
      ps.setString(2, transactionId);
      List<Map<String, String>> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(
              Map.of(
                  "aggregate_type", rs.getString(1),
                  "payload", rs.getString(2),
                  "status", rs.getString(3)));
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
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

  private Transaction queue(String amount, String src, String dst) {
    return as(() ->
        transactions.record(TransactionServiceIT.txn(amount, src, dst).skipQueue(false).build()));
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
