package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.EventPage;
import com.jblink.ledger.service.model.LedgerEvent;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Jledger ticket 10 (Q13, D-110.1): every applied transaction, sync or queued, leaves one {@code
 * transaction.applied} event in {@code ledger_events}, written in the posting's own database
 * transaction with the next per-tenant {@code seq}, and read back through the cursor feed.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, LedgerEventFeedIT.Dispatcher.class})
class LedgerEventFeedIT {

  static final String APPLIED = "transaction.applied";

  @TestConfiguration(proxyBeanMethods = false)
  static class Dispatcher {
    @Bean
    EnqueueRecorder enqueueRecorder() {
      return new EnqueueRecorder();
    }
  }

  static final class EnqueueRecorder implements OutboxDispatcher {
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

  @Autowired LedgerEventService feed;
  @Autowired TransactionService transactions;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MetadataService metadata;
  @Autowired TenantService tenants;
  @Autowired EnqueueRecorder enqueued;
  @Autowired LedgerEventSink sink;
  @Autowired TransactionTemplate tx;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("feed", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void aSyncPostingWritesOneAppliedEventWithTheCommittedTransaction() {
    String src = balance();
    String dst = balance();

    Transaction t =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("12.5", src, dst)
                    .allowOverdraft()
                    .metaData(Map.of("order", "o-1"))
                    .build()));

    List<LedgerEvent> applied = page(0, 100, APPLIED).events();
    assertThat(applied).hasSize(1);
    LedgerEvent e = applied.getFirst();
    assertThat(e.type()).isEqualTo(APPLIED);
    assertThat(e.aggregateType()).isEqualTo("transaction");
    assertThat(e.aggregateId()).isEqualTo(t.transactionId());
    assertThat(e.eventId()).isNotNull();
    assertThat(e.payload()).containsEntry("event", APPLIED);
    Map<String, Object> data = data(e);
    assertThat(data)
        .containsEntry("transaction_id", t.transactionId())
        .containsEntry("reference", t.reference())
        .containsEntry("source", src)
        .containsEntry("destination", dst)
        .containsEntry("currency", "USD")
        .containsEntry("status", "APPLIED")
        .containsEntry("hash", t.hash())
        .containsEntry("meta_data", Map.of("order", "o-1", "allow_overdraft", true));
    assertThat(data.get("precise_amount").toString()).isEqualTo("1250");
    assertThat(data.get("amount").toString()).isEqualTo("12.5");
  }

  @Test
  void thePayloadKeepsTheStateAtCommitAfterALaterMetadataUpdate() {
    String src = balance();
    String dst = balance();
    Transaction t =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("1", src, dst)
                    .allowOverdraft()
                    .metaData(Map.of("tier", "silver"))
                    .build()));

    as(() -> metadata.update(t.transactionId(), Map.of("tier", "gold")));

    LedgerEvent e = page(0, 100, APPLIED).events().getFirst();
    assertThat(data(e))
        .containsEntry("meta_data", Map.of("tier", "silver", "allow_overdraft", true));
    // The update is its own later event.
    assertThat(page(e.seq(), 100, "transaction.metadata.updated").events()).hasSize(1);
  }

  @Test
  void aQueuedPostingWritesTheAppliedEventWhenTheWorkerAppliesIt() {
    String src = balance();
    String dst = balance();
    Transaction parent =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("5", src, dst).allowOverdraft().skipQueue(false).build()));
    assertThat(page(0, 100, APPLIED).events()).isEmpty();
    assertThat(page(0, 100, "transaction.queued").events()).hasSize(1);

    TaskOutcome outcome = processor.process(taskFor(parent.transactionId()));

    assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
    List<LedgerEvent> applied = page(0, 100, APPLIED).events();
    assertThat(applied).hasSize(1);
    assertThat(data(applied.getFirst()))
        .containsEntry("transaction_id", outcome.queueCopy().transactionId())
        .containsEntry("parent_transaction", parent.transactionId())
        .containsEntry("status", "APPLIED");
  }

  @Test
  void concurrentPostsGiveAFeedWithNoGapsAndNoDuplicates() throws Exception {
    int threads = 8;
    int perThread = 5;
    List<String[]> pairs = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      pairs.add(new String[] {balance(), balance()});
    }
    long before = all().size();
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    try {
      List<Future<?>> done = new ArrayList<>();
      for (String[] pair : pairs) {
        done.add(
            pool.submit(() -> {
              for (int n = 0; n < perThread; n++) {
                as(() ->
                    transactions.record(
                        TransactionServiceIT.txn("1", pair[0], pair[1]).allowOverdraft().build()));
              }
            }));
      }
      for (Future<?> f : done) {
        f.get();
      }
    } finally {
      pool.shutdownNow();
    }

    List<LedgerEvent> events = all();
    assertThat(events.stream().mapToLong(LedgerEvent::seq).toArray())
        .containsExactly(LongStream.rangeClosed(1, events.size()).toArray());
    assertThat(events).hasSize((int) before + threads * perThread);
    assertThat(
            events.stream()
                .filter(e -> e.type().equals(APPLIED))
                .map(LedgerEvent::aggregateId)
                .distinct())
        .hasSize(threads * perThread);
  }

  @Test
  void aRolledBackChangeLeavesNoEventAndNoSeqGap() {
    long last = lastSeq();

    assertThatThrownBy(() ->
            as(() ->
                tx.execute(status -> {
                  sink.emit("probe.event", "probe", "p1", "probe:p1", payload("probe.event"));
                  throw new IllegalStateException("roll back");
                })))
        .hasMessage("roll back");
    assertThat(lastSeq()).isEqualTo(last);

    as(() ->
        tx.execute(status -> {
          sink.emit("probe.event", "probe", "p2", "probe:p2", payload("probe.event"));
          return null;
        }));
    List<LedgerEvent> after = page(last, 100, null).events();
    assertThat(after).extracting(LedgerEvent::seq).containsExactly(last + 1);
    assertThat(after.getFirst().aggregateId()).isEqualTo("p2");
  }

  @Test
  void aReplayedEventIsRecordedOnce() {
    long last = lastSeq();
    as(() ->
        tx.execute(status -> {
          sink.emit("probe.event", "probe", "p1", "probe:same", payload("probe.event"));
          sink.emit("probe.event", "probe", "p1", "probe:same", payload("probe.event"));
          return null;
        }));
    as(() ->
        tx.execute(status -> {
          sink.emit("probe.event", "probe", "p1", "probe:same", payload("probe.event"));
          return null;
        }));

    assertThat(page(last, 100, null).events())
        .extracting(LedgerEvent::seq)
        .containsExactly(last + 1);
  }

  @Test
  void theCursorPagesThroughTheFeedAndTenantsAreIsolated() {
    String src = balance();
    String dst = balance();
    for (int i = 0; i < 3; i++) {
      as(() ->
          transactions.record(TransactionServiceIT.txn("1", src, dst).allowOverdraft().build()));
    }

    EventPage first = page(0, 2, APPLIED);
    assertThat(first.events()).hasSize(2);
    assertThat(first.nextCursor()).isEqualTo(first.events().getLast().seq());
    EventPage second = page(first.nextCursor(), 2, APPLIED);
    assertThat(second.events()).hasSize(1);
    EventPage empty = page(second.nextCursor(), 2, APPLIED);
    assertThat(empty.events()).isEmpty();
    assertThat(empty.nextCursor()).isEqualTo(second.nextCursor());

    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();
    assertThat(TenantContext.callAs(other, () -> feed.feed(0, 100, null)).events()).isEmpty();
  }

  private List<LedgerEvent> all() {
    List<LedgerEvent> out = new ArrayList<>();
    long cursor = 0;
    while (true) {
      EventPage p = page(cursor, 100, null);
      out.addAll(p.events());
      if (p.events().isEmpty()) {
        return out;
      }
      cursor = p.nextCursor();
    }
  }

  private long lastSeq() {
    List<LedgerEvent> events = all();
    return events.isEmpty() ? 0 : events.getLast().seq();
  }

  private EventPage page(long after, int limit, String type) {
    return as(() -> feed.feed(after, limit, type));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(LedgerEvent e) {
    return (Map<String, Object>) e.payload().get("data");
  }

  private static Map<String, Object> payload(String event) {
    Map<String, Object> p = new HashMap<>();
    p.put("event", event);
    return p;
  }

  private TransactionTask taskFor(String parentId) {
    OutboxEvent event =
        Awaitility.await()
            .atMost(Duration.ofSeconds(10))
            .until(
                () ->
                    enqueued.delivered.stream()
                        .filter(e -> parentId.equals(e.payload().get("parent_transaction_id")))
                        .findFirst()
                        .orElse(null),
                e -> e != null);
    return TransactionTask.fromFields(event.payload());
  }

  private String balance() {
    return as(() -> balances.create(new NewBalance(ledger, "USD", null, 100L, null, Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
