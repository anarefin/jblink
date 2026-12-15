package com.jblink.ledger.service.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.OutboxService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The outbox relay against PostgreSQL (04 §8): claim with {@code FOR UPDATE SKIP LOCKED}, backoff
 * and {@code failed}, per-aggregate order, retention purge, and its metrics. The after-commit fast
 * path is off here, so only the relay delivers.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.outbox.fast-path-concurrency=0"})
@Import({LedgerContainersConfiguration.class, OutboxRelayIT.Beans.class})
class OutboxRelayIT {

  @Autowired OutboxRelay relay;
  @Autowired OutboxService outbox;
  @Autowired ScriptedDispatcher dispatcher;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Beans {
    @Bean
    ScriptedDispatcher scriptedDispatcher() {
      return new ScriptedDispatcher();
    }

    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  /**
   * Fails the events matching {@link #failWhen}; records the order of the rest, by dedup key
   * without the test's run prefix.
   */
  static final class ScriptedDispatcher implements OutboxDispatcher {
    volatile Predicate<OutboxEvent> failWhen = e -> false;
    volatile Predicate<OutboxEvent> deferWhen = e -> false;
    final List<String> deliveredKeys = new CopyOnWriteArrayList<>();

    @Override
    public OutboxEventType type() {
      return OutboxEventType.ENQUEUE;
    }

    @Override
    public void dispatch(OutboxEvent event) {
      if (deferWhen.test(event)) {
        throw new OutboxDeferral("an earlier event is still pending");
      }
      if (failWhen.test(event)) {
        throw new IllegalStateException("redis unavailable");
      }
      String key = event.dedupKey();
      if (key != null) {
        deliveredKeys.add(key.substring(key.indexOf('|') + 1));
      }
    }
  }

  /** Prefixes this test's aggregates and dedup keys: the outbox table is shared by every test. */
  private final String run = UUID.randomUUID().toString().substring(0, 8) + "|";

  /**
   * Completes what earlier tests left undelivered: a poll claims only the oldest {@code batch-size}
   * due events, so enough leftovers would keep it from reaching this test's.
   */
  @BeforeEach
  void setUp() {
    dispatcher.failWhen = e -> false;
    dispatcher.deferWhen = e -> false;
    dispatcher.deliveredKeys.clear();
    superuser(
        "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now(),"
            + " locked_until = NULL WHERE id > ? AND status IN ('pending', 'processing')",
        0);
  }

  @Test
  void aDeliveredEventIsCompletedAndItsLagTimed() {
    long id = insert("agg", "k1", 5);

    relay.relayOnce();

    assertThat(status(id)).isEqualTo("completed");
    assertThat(dispatcher.deliveredKeys).contains("k1");
    assertThat(meters.find(OutboxRelay.LAG_METRIC).tag("event_type", "ENQUEUE").timer())
        .isNotNull()
        .satisfies(t -> assertThat(t.count()).isPositive());
  }

  // 04 §8 on failure: attempts + 1, next_attempt_at by backoff, last_error; then delivered.
  @Test
  void aFailedDispatchBacksOffAndIsRetried() {
    long id = insert("agg", "k-retry", 5);
    dispatcher.failWhen = e -> id == e.id();

    relay.relayOnce();

    Map<String, Object> row = row(id);
    assertThat(row)
        .containsEntry("status", "pending")
        .containsEntry("attempts", 1)
        .containsEntry("due_later", true);
    assertThat((String) row.get("last_error")).contains("redis unavailable");

    // Not due yet: the next poll leaves it alone.
    relay.relayOnce();
    assertThat(row(id)).containsEntry("attempts", 1);

    dispatcher.failWhen = e -> false;
    makeDue(id);
    relay.relayOnce();
    assertThat(status(id)).isEqualTo("completed");
    assertThat(dispatcher.deliveredKeys).containsOnlyOnce("k-retry");
  }

  // Item 14: an event that must wait (behind an older event of its aggregate) is due
  // again later but spends no attempt, so waiting never parks it.
  @Test
  void aDeferredEventWaitsWithoutSpendingAnAttempt() {
    long id = insert("agg", "k-defer", 2);
    dispatcher.deferWhen = e -> id == e.id();

    for (int i = 0; i < 4; i++) {
      relay.relayOnce();
      assertThat(row(id))
          .containsEntry("status", "pending")
          .containsEntry("attempts", 0)
          .containsEntry("due_later", true);
      makeDue(id);
    }

    dispatcher.deferWhen = e -> false;
    relay.relayOnce();
    assertThat(status(id)).isEqualTo("completed");
  }

  // Item 14 follow-up: deferral is capped by the event's age (ledger.outbox.max-deferral): an event
  // still waiting past it is parked and counted, never deferred forever.
  @Test
  void aDeferredEventOlderThanTheCapIsParked() {
    long id = insert("agg", "k-defer-cap", 5);
    dispatcher.deferWhen = e -> id == e.id();
    double before = failedCount();
    superuser(
        "UPDATE ledger.outbox_events SET created_at = now() - interval '2 hours' WHERE id = ?", id);

    relay.relayOnce();

    assertThat(row(id)).containsEntry("status", "failed");
    assertThat((String) row(id).get("last_error")).contains("deferred");
    assertThat(failedCount()).isEqualTo(before + 1);
  }

  // 04 §8: at max_attempts the event is failed, counted and logged.
  @Test
  void anEventFailingMaxAttemptsTimesIsParkedAsFailed() {
    long id = insert("agg", "k-poison", 2);
    dispatcher.failWhen = e -> id == e.id();
    double before = failedCount();

    relay.relayOnce();
    makeDue(id);
    relay.relayOnce();

    assertThat(row(id)).containsEntry("status", "failed").containsEntry("attempts", 2);
    assertThat(failedCount()).isEqualTo(before + 1);
    makeDue(id);
    relay.relayOnce();
    assertThat(row(id)).containsEntry("attempts", 2);
  }

  // 04 §8 ordering: events of one aggregate go in id order, and none overtakes a failed one.
  @Test
  void eventsOfOneAggregateKeepTheirOrderWithinABatch() {
    long a1 = insert("agg-a", "a1", 5);
    long a2 = insert("agg-a", "a2", 5);
    long b1 = insert("agg-b", "b1", 5);
    dispatcher.failWhen = e -> e.id() == a1;

    relay.relayOnce();

    assertThat(dispatcher.deliveredKeys).contains("b1").doesNotContain("a1", "a2");
    assertThat(status(b1)).isEqualTo("completed");
    assertThat(row(a2)).containsEntry("status", "pending").containsEntry("attempts", 0);

    dispatcher.failWhen = e -> false;
    makeDue(a1);
    relay.relayOnce();
    assertThat(dispatcher.deliveredKeys.stream().filter(k -> k.startsWith("a")))
        .containsExactly("a1", "a2");
  }

  // D-4 (ticket 14): an event backing off holds the later events of its aggregate back across
  // polls, so a source balance's tasks reach its partition in acceptance order.
  @Test
  void aBackingOffEventHoldsBackTheLaterEventsOfItsAggregate() {
    long a1 = insert("agg-hold", "h1", 5);
    long a2 = insert("agg-hold", "h2", 5);
    dispatcher.failWhen = e -> e.id() == a1;
    relay.relayOnce();
    dispatcher.failWhen = e -> false;

    relay.relayOnce();

    assertThat(dispatcher.deliveredKeys).doesNotContain("h1", "h2");
    assertThat(status(a2)).isEqualTo("pending");
    makeDue(a1);
    relay.relayOnce();
    assertThat(dispatcher.deliveredKeys.stream().filter(k -> k.startsWith("h")))
        .containsExactly("h1", "h2");
  }

  // D-4: the after-commit fast path never delivers an event ahead of an earlier undelivered one
  // of the same aggregate; the relay delivers both, in order.
  @Test
  void theFastPathNeverOvertakesAnEarlierUndeliveredEvent() {
    long a1 = insert("agg-fast", "f1", 5);
    long a2 = insert("agg-fast", "f2", 5);

    assertThat(relay.deliver(List.of(a2))).isZero();

    assertThat(status(a2)).isEqualTo("pending");
    relay.relayOnce();
    assertThat(dispatcher.deliveredKeys.stream().filter(k -> k.startsWith("f")))
        .containsExactly("f1", "f2");
    assertThat(status(a1)).isEqualTo("completed");
  }

  // Two relays polling at once never claim the same event (FOR UPDATE SKIP LOCKED).
  @Test
  void twoConcurrentRelaysNeverClaimTheSameEvent() throws Exception {
    int n = 200;
    Set<Long> mine = new HashSet<>();
    for (int i = 0; i < n; i++) {
      mine.add(insert("agg-" + (i % 7), "c" + i, 5));
    }
    CountDownLatch start = new CountDownLatch(1);
    Set<Long> seen = ConcurrentHashMap.newKeySet();
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    List<Future<List<Long>>> relays = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int r = 0; r < 2; r++) {
        relays.add(
            pool.submit(() -> {
              start.await();
              List<Long> claimed = new ArrayList<>();
              do {
                List<OutboxEvent> batch;
                batch = outbox.claimDue(Set.of(OutboxEventType.ENQUEUE), 7, Duration.ofMinutes(1));
                // Delivered: an aggregate's next event is claimable only once this one is done.
                batch.forEach(e -> {
                  claimed.add(e.id());
                  seen.add(e.id());
                  outbox.completed(e.id());
                });
                // A batch can come back empty while the other relay holds the earlier events.
              } while (!seen.containsAll(mine) && System.nanoTime() < deadline);
              return claimed;
            }));
      }
      start.countDown();
    }
    List<Long> first = relays.get(0).get();
    List<Long> second = relays.get(1).get();
    try {
      assertThat(first).doesNotContainAnyElementsOf(second);
      assertThat(first).doesNotHaveDuplicates();
      assertThat(second).doesNotHaveDuplicates();
      Set<Long> all = new HashSet<>(first);
      all.addAll(second);
      assertThat(all).containsAll(mine);
      assertThat(first).isNotEmpty();
      assertThat(second).isNotEmpty();
    } finally {
      // Hand back other tests' events; complete ours so they do not crowd later batches.
      outbox.release(first);
      outbox.release(second);
      for (long id : mine) {
        superuser(
            "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now()"
                + " WHERE id = ?",
            id);
      }
    }
  }

  // 04 §8 / 09 §4: completed events past retention are purged; recent and undelivered ones stay.
  @Test
  void completedEventsPastRetentionArePurged() {
    long old = insert("agg", "old", 5);
    long recent = insert("agg", "recent", 5);
    long pending = insert("agg", "pending", 5);
    superuser(
        "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now() - interval"
            + " '8 days' WHERE id = ?",
        old);
    superuser(
        "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now() - interval"
            + " '1 day' WHERE id = ?",
        recent);
    superuser(
        "UPDATE ledger.outbox_events SET next_attempt_at = now() + interval '1 hour' WHERE id = ?",
        pending);

    assertThat(relay.purge()).isPositive();

    assertThat(row(old)).isEmpty();
    assertThat(status(recent)).isEqualTo("completed");
    assertThat(status(pending)).isEqualTo("pending");
  }

  @Test
  void undeliveredEventsAreGaugedPerType() {
    long id = insert("agg", "gauged", 5);
    superuser(
        "UPDATE ledger.outbox_events SET next_attempt_at = now() + interval '1 hour' WHERE id = ?",
        id);

    relay.refreshUndelivered();

    assertThat(meters.get(OutboxRelay.PENDING_METRIC).tag("event_type", "ENQUEUE").gauge().value())
        .isGreaterThanOrEqualTo(1);
    assertThat(meters.get(OutboxRelay.PENDING_METRIC).tag("event_type", "MONITOR_EVAL").gauge())
        .isNotNull();
  }

  private double failedCount() {
    var counter = meters.find(OutboxRelay.FAILED_METRIC).tag("event_type", "ENQUEUE").counter();
    return counter == null ? 0 : counter.count();
  }

  private long insert(String aggregate, String dedupKey, int maxAttempts) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.outbox_events (event_type, aggregate_type,"
                    + " aggregate_id, dedup_key, payload, max_attempts)"
                    + " VALUES ('ENQUEUE', 'balance', ?, ?, '{}'::jsonb, ?) RETURNING id")) {
      ps.setString(1, run + aggregate);
      ps.setString(2, run + dedupKey);
      ps.setInt(3, maxAttempts);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private void makeDue(long id) {
    superuser("UPDATE ledger.outbox_events SET next_attempt_at = now() WHERE id = ?", id);
  }

  private String status(long id) {
    return (String) row(id).get("status");
  }

  private Map<String, Object> row(long id) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT status, attempts, last_error, next_attempt_at > now() AS due_later"
                    + " FROM ledger.outbox_events WHERE id = ?")) {
      ps.setLong(1, id);
      try (ResultSet rs = ps.executeQuery()) {
        if (!rs.next()) {
          return Map.of();
        }
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("status", rs.getString("status"));
        row.put("attempts", rs.getInt("attempts"));
        row.put("last_error", rs.getString("last_error"));
        row.put("due_later", rs.getBoolean("due_later"));
        return row;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void superuser(String sql, long id) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setLong(1, id);
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
