package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.service.BalanceMonitorService;
import com.jblink.ledger.service.BulkTransactionService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.EventPage;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.LedgerEvent;
import com.jblink.ledger.service.model.NewBalanceMonitor;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Jledger ticket 11 (Q13, D-111.1): every event family lands in {@code ledger_events} exactly once,
 * in the commit transaction of its change, with {@code payload.data} the aggregate as committed; a
 * rolled-back change leaves no event. Observed only through the pull feed ({@link
 * LedgerEventService}).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
class LedgerEventWritersIT extends CoalescingSupport {

  @Autowired LedgerEventService feed;
  @Autowired InflightService inflight;
  @Autowired BulkTransactionService bulk;
  @Autowired BalanceMonitorService monitors;
  @Autowired BulkEventWriter bulkEvents;
  @Autowired TransactionTemplate tx;

  @BeforeEach
  void setUp() {
    tenant(Map.of());
  }

  @Test
  void ledgerCreatedCarriesTheLedgerAsCreated() {
    long after = lastSeq();
    String id = as(() -> ledgers.create(new NewLedger("cards", Map.of("team", "ops")))).ledgerId();

    LedgerEvent e = only(after, "ledger.created");
    assertThat(e.aggregateId()).isEqualTo(id);
    assertThat(data(e))
        .containsEntry("ledger_id", id)
        .containsEntry("name", "cards")
        .containsEntry("meta_data", Map.of("team", "ops"))
        .containsKey("created_at");
  }

  @Test
  void balanceCreatedCarriesTheBalanceAsCreated() {
    long after = lastSeq();
    String id = balance();

    LedgerEvent e = only(after, "balance.created");
    assertThat(e.aggregateId()).isEqualTo(id);
    assertThat(data(e))
        .containsEntry("balance_id", id)
        .containsEntry("ledger_id", ledger)
        .containsEntry("currency", "USD")
        .containsEntry("version", 1)
        .containsKey("created_at");
    assertThat(data(e).get("balance").toString()).isEqualTo("0");
  }

  @Test
  void anInflightCommitWritesOneAppliedEventWithTheChildAsCommitted() {
    String src = balance();
    String dst = balance();
    Transaction hold = queue(txn("100", src, dst).sync().allowOverdraft().inflight());
    assertThat(data(only(0, "transaction.inflight"))).containsEntry("status", "INFLIGHT");
    long after = lastSeq();

    Transaction child = act(hold.transactionId(), InflightAction.COMMIT, 3000L);

    LedgerEvent e = only(after, "transaction.applied");
    assertThat(e.aggregateId()).isEqualTo(hold.transactionId());
    assertThat(e.payload())
        .containsEntry("transaction_id", child.transactionId())
        .containsEntry("parent_transaction_id", hold.transactionId());
    assertThat(data(e))
        .containsEntry("transaction_id", child.transactionId())
        .containsEntry("parent_transaction", hold.transactionId())
        .containsEntry("status", "APPLIED")
        .containsEntry("inflight", false);
    assertThat(data(e).get("precise_amount").toString()).isEqualTo("3000");
  }

  @Test
  void anInflightVoidWritesOneVoidEventWithTheChildAsCommitted() {
    String src = balance();
    String dst = balance();
    Transaction hold = queue(txn("100", src, dst).sync().allowOverdraft().inflight());
    long after = lastSeq();

    Transaction child = act(hold.transactionId(), InflightAction.VOID, null);

    LedgerEvent e = only(after, "transaction.void");
    assertThat(data(e))
        .containsEntry("transaction_id", child.transactionId())
        .containsEntry("parent_transaction", hold.transactionId())
        .containsEntry("status", "VOID");
    assertThat(data(e).get("precise_amount").toString()).isEqualTo("10000");
  }

  @Test
  void aRejectedTaskWritesOneRejectedEventWithTheCopyAsCommitted() {
    Transaction parent = queue(txn("75", balance(), balance()));
    TransactionTask task = task(parent);
    assertThat(processor.process(task).kind()).isEqualTo(TaskOutcome.Kind.FAILED);
    long after = lastSeq();

    rejecter.reject(task, "insufficient funds in source balance", "insufficient_funds");
    rejecter.reject(task, "again", "other");

    LedgerEvent e = only(after, "transaction.rejected");
    assertThat(e.payload())
        .containsEntry("transaction_id", task.transactionId())
        .containsEntry("parent_transaction_id", parent.transactionId());
    assertThat(data(e))
        .containsEntry("transaction_id", task.transactionId())
        .containsEntry("parent_transaction", parent.transactionId())
        .containsEntry("reference", parent.reference() + "_q")
        .containsEntry("status", "REJECTED");
    @SuppressWarnings("unchecked")
    Map<String, Object> meta = (Map<String, Object>) data(e).get("meta_data");
    assertThat(meta)
        .containsEntry(QueueCopies.REJECTION_REASON, "insufficient funds in source balance");
  }

  @Test
  void aSiblingRejectedInACoalescedBatchWritesOneRejectedEventWithItsCopy() {
    String src = funded("100");
    String dst = balance();
    Transaction leader = queue(txn("30", src, dst));
    Transaction tooBig = queue(txn("80", src, dst));
    long after = lastSeq();

    assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

    LedgerEvent e = only(after, "transaction.rejected");
    Transaction copy = byReference(tooBig.reference() + "_q");
    assertThat(data(e))
        .containsEntry("transaction_id", copy.transactionId())
        .containsEntry("parent_transaction", tooBig.transactionId())
        .containsEntry("status", "REJECTED");
  }

  @Test
  void anAsyncBulkBatchWritesOneBulkEventWithTheBatchAsFinished() {
    String src = balance();
    String dst = balance();
    long after = lastSeq();

    BulkResult result =
        as(() ->
            bulk.submit(
                new NewBulkTransaction(
                    List.of(
                        txn("1", src, dst).sync().allowOverdraft().build(),
                        txn("2", src, dst).sync().allowOverdraft().build()),
                    false,
                    false,
                    true,
                    true)));
    assertThat(result.status()).isEqualTo(BulkResult.PROCESSING);
    Awaitility.await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> events(after).stream().anyMatch(e -> e.type().startsWith("bulk_")));

    LedgerEvent e = only(after, "bulk_transaction.applied");
    assertThat(e.aggregateType()).isEqualTo("bulk");
    assertThat(e.aggregateId()).isEqualTo(result.batchId());
    assertThat(data(e))
        .containsEntry("batch_id", result.batchId())
        .containsEntry("status", "applied")
        .containsEntry("transaction_count", 2)
        .containsEntry("transactions", Map.of("APPLIED", 2));
  }

  @Test
  void aFiringMonitorWritesOneMonitorEventWithTheMonitorAndTheBalance() {
    String watched = balance();
    BalanceMonitor m =
        as(() ->
            monitors.create(
                new NewBalanceMonitor(
                    watched, "balance", "<", new BigDecimal("10"), 100, null, "low", "edge")));
    long after = lastSeq();

    assertThat(as(() -> monitors.evaluate(snapshot(watched, 2, 500)))).isEqualTo(1);
    as(() -> monitors.evaluate(snapshot(watched, 2, 500)));

    LedgerEvent e = only(after, "balance.monitor");
    assertThat(e.aggregateId()).isEqualTo(m.monitorId());
    assertThat(data(e)).containsEntry("monitor_id", m.monitorId());
    @SuppressWarnings("unchecked")
    Map<String, Object> balance = (Map<String, Object>) data(e).get("balance");
    assertThat(balance).containsEntry("balance_id", watched).containsEntry("version", 2);
  }

  @Test
  void aRolledBackChangeOfEachFamilyLeavesNoEvent() {
    String src = balance();
    String dst = balance();
    Transaction hold = queue(txn("100", src, dst).sync().allowOverdraft().inflight());
    Transaction parent = queue(txn("75", balance(), balance()));
    TransactionTask task = task(parent);
    String watched = balance();
    as(() ->
        monitors.create(
            new NewBalanceMonitor(
                watched, "balance", "<", new BigDecimal("10"), 100, null, null, "edge")));
    long after = lastSeq();

    rolledBack(() -> ledgers.create(new NewLedger("gone", Map.of())));
    rolledBack(this::balance);
    rolledBack(() -> {
      bulkEvents.write("bulk_rolled_back", BulkResult.APPLIED, 1, null);
      return null;
    });
    rolledBack(() -> act(hold.transactionId(), InflightAction.VOID, null));
    rolledBack(() -> rejecter.reject(task, "insufficient funds", "insufficient_funds"));
    rolledBack(() -> monitors.evaluate(snapshot(watched, 2, 500)));

    assertThat(events(after)).isEmpty();
  }

  // --- helpers ---

  private void rolledBack(java.util.function.Supplier<?> work) {
    assertThatThrownBy(() ->
            as(() ->
                tx.execute(status -> {
                  work.get();
                  throw new IllegalStateException("roll back");
                })))
        .hasMessage("roll back");
  }

  private Transaction act(String id, InflightAction action, Long precise) {
    return as(() ->
            inflight.act(
                new InflightActionRequest(
                    id,
                    action,
                    null,
                    precise == null ? null : BigInteger.valueOf(precise),
                    null,
                    true)))
        .transaction();
  }

  private static BalanceSnapshot snapshot(String balance, long version, long amount) {
    BigInteger b = BigInteger.valueOf(amount);
    return new BalanceSnapshot(
        balance, version, b, b, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);
  }

  /** The one event of {@code type} after {@code after}; fails if there are none or several. */
  private LedgerEvent only(long after, String type) {
    List<LedgerEvent> matching = events(after).stream().filter(e -> e.type().equals(type)).toList();
    assertThat(matching).as(type).hasSize(1);
    LedgerEvent e = matching.getFirst();
    assertThat(e.payload()).containsEntry("event", type).containsKey("data");
    return e;
  }

  private List<LedgerEvent> events(long after) {
    List<LedgerEvent> out = new ArrayList<>();
    long cursor = after;
    while (true) {
      long from = cursor;
      EventPage p = as(() -> feed.feed(from, 100, null));
      if (p.events().isEmpty()) {
        return out;
      }
      out.addAll(p.events());
      cursor = p.nextCursor();
    }
  }

  private long lastSeq() {
    List<LedgerEvent> all = events(0);
    return all.isEmpty() ? 0 : all.getLast().seq();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(LedgerEvent e) {
    return (Map<String, Object>) e.payload().get("data");
  }
}
