package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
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
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The queued accept path against PostgreSQL (03 §3 step 6, TE-1, TE-2, D-13, CG-5, 04 §3.2). Ports
 * Jblink {@code api/transaction_queue_durability_test.go} at the service seam. A recording ENQUEUE
 * dispatcher stands in for Redis (the Redis dispatcher is in the {@code queue} package).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import({LedgerContainersConfiguration.class, QueuedTransactionServiceIT.Dispatcher.class})
class QueuedTransactionServiceIT {

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired RecordingDispatcher dispatcher;

  @MockitoSpyBean OutboxEventRepository outboxWrites;

  @TestConfiguration(proxyBeanMethods = false)
  static class Dispatcher {
    @Bean
    RecordingDispatcher recordingDispatcher() {
      return new RecordingDispatcher();
    }
  }

  /** Records what it is asked to deliver. */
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

  String ledger;

  @BeforeEach
  void setUp() {
    ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
  }

  @AfterEach
  void unspy() {
    reset(outboxWrites);
  }

  // TestQueuedTransactionIsSavedBeforeAnswer, TE-1: the QUEUED parent and its ENQUEUE event are
  // committed by the time the call returns.
  @Test
  void aQueuedTransferIsSavedWithItsEnqueueEventBeforeItReturns() {
    String src = balance("USD");
    String dst = balance("USD");

    RecordedTransaction recorded = queue(qtxn("12.5", src, dst).allowOverdraft().build());
    Transaction t = recorded.transaction();

    assertThat(recorded.replayed()).isFalse();
    assertThat(t.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(t.skipQueue()).isFalse();
    assertThat(t.preciseAmount()).isEqualTo(BigInteger.valueOf(1250));
    assertThat(t.metaData()).containsEntry("QUEUED_PARENT_TRANSACTION", t.transactionId());

    List<Map<String, Object>> rows = transactionRows();
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst())
        .containsEntry("transaction_id", t.transactionId())
        .containsEntry("status", "QUEUED")
        .containsEntry("has_fingerprint", true);

    List<Map<String, Object>> events = outboxRows();
    assertThat(events).hasSize(1);
    Map<String, Object> event = events.getFirst();
    assertThat(event)
        .containsEntry("event_type", "ENQUEUE")
        .containsEntry("aggregate_type", "balance")
        .containsEntry("aggregate_id", src);
    String copyId = (String) event.get("dedup_key");
    assertThat(copyId).startsWith("txn_").isNotEqualTo(t.transactionId());
    Map<String, Object> payload =
        JsonMapper.builder()
            .build()
            .readValue((String) event.get("payload"), new TypeReference<Map<String, Object>>() {});
    assertThat(payload)
        .doesNotContainKey("tenant_id")
        .containsEntry("transaction_id", copyId)
        .containsEntry("parent_transaction_id", t.transactionId())
        .containsEntry("attempt", 0)
        .containsEntry("source_balance_id", src)
        .containsKey("enqueued_at");

    // Nothing is applied until a worker takes the task (ticket 14).
    assertThat(get(src).debitBalance()).isZero();
    assertThat(get(dst).creditBalance()).isZero();
  }

  // 04 §3.2 step 2: the after-commit hook delivers the task and marks the
  // event completed.
  @Test
  void theTaskIsDeliveredAfterCommitAndTheEventCompleted() {
    String src = balance("USD");
    String dst = balance("USD");

    Transaction t = queue(qtxn("1", src, dst).allowOverdraft().build()).transaction();

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> assertThat(outboxRows().getFirst()).containsEntry("status", "completed"));
    OutboxEvent delivered =
        dispatcher.delivered.stream()
            .filter(e -> e.payload().get("parent_transaction_id").equals(t.transactionId()))
            .findFirst()
            .orElseThrow();
    TransactionTask task = TransactionTask.fromFields(delivered.payload());
    assertThat(task.parentTransactionId()).isEqualTo(t.transactionId());
    assertThat(task.transactionId()).isEqualTo(delivered.dedupKey());
  }

  // TE-1 atomicity: when the event cannot be written, the QUEUED row rolls back with it.
  @Test
  void theQueuedRowAndItsEventCommitOrRollBackTogether() {
    String src = balance("USD");
    String dst = balance("USD");
    doThrow(new IllegalStateException("outbox insert failed"))
        .when(outboxWrites)
        .insert(anyString(), anyString(), anyString(), anyString(), any(), anyInt());

    assertThatThrownBy(() -> queue(qtxn("1", src, dst).allowOverdraft().build()))
        .hasMessageContaining("outbox insert failed");

    assertThat(transactionRows()).isEmpty();
    assertThat(outboxRows()).isEmpty();
  }

  // TE-2a / TE-2b (D-13) on the queued path; Jblink's
  // TestQueuedTransactionDuplicateReferenceConflicts
  // answers a different body with a conflict here.
  @Test
  void aRepeatedReferenceReplaysTheQueuedParentOrConflicts() {
    String src = balance("USD");
    String dst = balance("USD");
    NewTransaction request = qtxn("5", src, dst).allowOverdraft().reference("ref-q-1").build();
    Transaction first = queue(request).transaction();

    RecordedTransaction again =
        queue(qtxn("5", src, dst).allowOverdraft().reference("ref-q-1").build());
    assertThat(again.replayed()).isTrue();
    assertThat(again.transaction().transactionId()).isEqualTo(first.transactionId());
    assertThat(again.transaction().status()).isEqualTo(TransactionStatus.QUEUED);

    assertThatThrownBy(
            () -> queue(qtxn("6", src, dst).allowOverdraft().reference("ref-q-1").build()))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TXN_IDEMPOTENCY_MISMATCH);
              assertThat(e.details())
                  .isEqualTo(
                      Map.of("transaction_id", first.transactionId(), "reference", "ref-q-1"));
            });

    assertThat(transactionRows()).hasSize(1);
    assertThat(outboxRows()).hasSize(1);
  }

  // TE-2c: concurrent identical requests store one parent and one event; the rest replay.
  @Test
  void concurrentIdenticalRequestsStoreOneParent() throws Exception {
    String src = balance("USD");
    String dst = balance("USD");
    int n = 8;
    List<Future<RecordedTransaction>> answers = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < n; i++) {
        answers.add(
            pool.submit(
                () -> queue(qtxn("3", src, dst).allowOverdraft().reference("ref-race").build())));
      }
    }
    List<RecordedTransaction> results = new ArrayList<>();
    for (Future<RecordedTransaction> f : answers) {
      results.add(f.get());
    }
    assertThat(results).filteredOn(r -> !r.replayed()).hasSize(1);
    assertThat(results.stream().map(r -> r.transaction().transactionId()).distinct()).hasSize(1);
    assertThat(transactionRows()).hasSize(1);
    assertThat(outboxRows()).hasSize(1);
  }

  // TestQueuedTransactionWithUnknownBalanceIsNotAccepted, and D-1 / D-15 as on the sync path.
  @Test
  void aRequestTheSyncPathWouldRefusePersistsNothing() {
    String dst = balance("USD");
    String eur = balance("EUR");

    assertCode(
        () -> queue(qtxn("1", "bln_missing", dst).build()),
        ErrorCode.BAL_NOT_FOUND,
        "Balance with ID 'bln_missing' not found");
    assertCode(
        () -> queue(qtxn("1", eur, dst).allowOverdraft().build()),
        ErrorCode.TXN_VALIDATION_ERROR,
        "currency mismatch");

    assertThat(transactionRows()).isEmpty();
    assertThat(outboxRows()).isEmpty();
  }

  // 03 §3 step 3: indicators are resolved, and created, before the parent is persisted.
  @Test
  void anIndicatorSourceIsCreatedBeforeThePersist() {
    String dst = balance("USD");

    // Indicators are global: a fresh one does not exist yet.
    String indicator = "@q_" + UUID.randomUUID().toString().substring(0, 8);
    Transaction t = queue(qtxn("2", indicator, dst).allowOverdraft().build()).transaction();

    Balance world = balances.getByIndicator(indicator, "USD");
    assertThat(t.source()).isEqualTo(world.balanceId());
    assertThat(outboxRows().getFirst()).containsEntry("aggregate_id", world.balanceId());
  }

  /** A request without {@code skip_queue}. */
  private static TransactionServiceIT.Builder qtxn(String amount, String source, String dest) {
    return TransactionServiceIT.txn(amount, source, dest).skipQueue(false);
  }

  private RecordedTransaction queue(NewTransaction t) {
    return transactions.submit(t);
  }

  private Balance get(String id) {
    return balances.get(id, false);
  }

  private String balance(String currency) {
    return balances.create(new NewBalance(ledger, currency, 100L, null, Map.of())).balanceId();
  }

  private List<Map<String, Object>> transactionRows() {
    return query(
        "SELECT transaction_id, status, request_fingerprint IS NOT NULL AS has_fingerprint"
            + " FROM ledger.transactions WHERE source IN (SELECT balance_id FROM ledger.balances"
            + " WHERE ledger_id = ?) ORDER BY id");
  }

  private List<Map<String, Object>> outboxRows() {
    return query(
        "WITH mine AS (SELECT balance_id FROM ledger.balances WHERE ledger_id = ?)"
            + " SELECT event_type, aggregate_type, aggregate_id, dedup_key, payload::text AS"
            + " payload, status, attempts FROM ledger.outbox_events WHERE (aggregate_id IN"
            + " (SELECT balance_id FROM mine) OR aggregate_id IN (SELECT source FROM"
            + " ledger.transactions WHERE destination IN (SELECT balance_id FROM mine)))"
            + " AND event_type = 'ENQUEUE' ORDER BY id");
  }

  private List<Map<String, Object>> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      // Scoped to this test's ledger: the tables are shared with every other test.
      ps.setString(1, ledger);
      List<Map<String, Object>> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        ResultSetMetaData md = rs.getMetaData();
        while (rs.next()) {
          Map<String, Object> row = new LinkedHashMap<>();
          for (int i = 1; i <= md.getColumnCount(); i++) {
            row.put(md.getColumnLabel(i), rs.getObject(i));
          }
          rows.add(row);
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
}
