package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.persistence.repository.LedgerEventRepository;
import com.jblink.ledger.service.LedgerEventSequencer;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.model.EventPage;
import com.jblink.ledger.service.model.LedgerEvent;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * ADR 0006: events are written without a seq and get one after commit, from the sequencer. Seqs
 * follow commit order, not the order transactions started in, and an event still uncommitted is
 * never skipped: it gets the next seq once it commits.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.events.sequencer.catch-up-on-read=false"})
@Import(LedgerContainersConfiguration.class)
class LedgerEventSequencerIT {

  @Autowired LedgerEventSequencer sequencer;
  @Autowired LedgerEventService feed;
  @Autowired LedgerEventSink sink;
  @Autowired LedgerEventRepository repository;
  @Autowired EntityManager entityManager;
  @Autowired TransactionTemplate tx;

  @Test
  void aPostingWritesItsEventWithoutASeqUntilTheSequencerRuns() {
    long last = drainAndLastSeq();
    String id = "p-" + UUID.randomUUID();
    tx.execute(_ -> {
      sink.emit("probe.event", "probe", id, "probe:" + id, payload());
      return null;
    });
    assertThat(after(last)).isEmpty();

    assertThat(sequencer.drain()).isEqualTo(1);

    assertThat(after(last)).extracting(LedgerEvent::aggregateId).containsExactly(id);
    assertThat(after(last)).extracting(LedgerEvent::seq).containsExactly(last + 1);
  }

  // The case xid order gets wrong: "early" takes its xid first, then commits after "late". The
  // event of the transaction that committed first must get the lower seq.
  @Test
  void seqsFollowCommitOrderNotTheOrderTransactionsStarted() throws Exception {
    long last = drainAndLastSeq();
    String early = "early-" + UUID.randomUUID();
    String late = "late-" + UUID.randomUUID();
    CountDownLatch earlyHasXid = new CountDownLatch(1);
    CountDownLatch lateCommitted = new CountDownLatch(1);

    CompletableFuture<Void> first =
        CompletableFuture.runAsync(() ->
            tx.execute(_ -> {
              entityManager.createNativeQuery("SELECT pg_current_xact_id()").getSingleResult();
              earlyHasXid.countDown();
              await(lateCommitted);
              sink.emit("probe.event", "probe", early, "probe:" + early, payload());
              return null;
            }));
    await(earlyHasXid);
    tx.execute(_ -> {
      sink.emit("probe.event", "probe", late, "probe:" + late, payload());
      return null;
    });
    lateCommitted.countDown();
    first.get(30, TimeUnit.SECONDS);

    sequencer.drain();

    assertThat(after(last)).extracting(LedgerEvent::aggregateId).containsExactly(late, early);
  }

  @Test
  void anUncommittedEventIsNeverSkippedOver() throws Exception {
    long last = drainAndLastSeq();
    String open = "open-" + UUID.randomUUID();
    String done = "done-" + UUID.randomUUID();
    CountDownLatch written = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);

    CompletableFuture<Void> pending =
        CompletableFuture.runAsync(() ->
            tx.execute(_ -> {
              repository.insertPending(
                  UUID.randomUUID(), "probe:" + open, "probe.event", "probe", open, payload());
              written.countDown();
              await(release);
              return null;
            }));
    await(written);
    tx.execute(_ -> {
      sink.emit("probe.event", "probe", done, "probe:" + done, payload());
      return null;
    });

    sequencer.drain();
    assertThat(after(last)).extracting(LedgerEvent::aggregateId).containsExactly(done);

    release.countDown();
    pending.get(30, TimeUnit.SECONDS);
    sequencer.drain();

    List<LedgerEvent> events = after(last);
    assertThat(events).extracting(LedgerEvent::aggregateId).containsExactly(done, open);
    assertThat(events).extracting(LedgerEvent::seq).containsExactly(last + 1, last + 2);
  }

  @Test
  void aKeyAlreadySequencedIsDroppedWithoutUsingASeq() {
    long last = drainAndLastSeq();
    String id = "dup-" + UUID.randomUUID();
    for (int i = 0; i < 2; i++) {
      tx.execute(_ -> {
        sink.emit("probe.event", "probe", id, "probe:" + id, payload());
        return null;
      });
      sequencer.drain();
    }
    // Written straight to the inbox, past the writer's own check: the sequencer drops it too.
    tx.execute(_ -> {
      repository.insertPending(
          UUID.randomUUID(), "probe:" + id, "probe.event", "probe", id, payload());
      return null;
    });
    sequencer.drain();

    assertThat(after(last)).extracting(LedgerEvent::seq).containsExactly(last + 1);
    Long depth = tx.execute(_ -> repository.inboxDepth());
    assertThat(depth).isZero();
  }

  private long drainAndLastSeq() {
    sequencer.drain();
    List<LedgerEvent> all = after(0);
    return all.isEmpty() ? 0 : all.getLast().seq();
  }

  private List<LedgerEvent> after(long cursor) {
    List<LedgerEvent> out = new ArrayList<>();
    long c = cursor;
    while (true) {
      EventPage p = feed.feed(c, LedgerEventService.MAX_LIMIT, "probe.event");
      if (p.events().isEmpty()) {
        return out;
      }
      out.addAll(p.events());
      c = p.nextCursor();
    }
  }

  private static Map<String, Object> payload() {
    Map<String, Object> p = new HashMap<>();
    p.put("event", "probe.event");
    return p;
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("timed out");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
