package com.jblink.ledger.queue.hotlane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doThrow;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.queue.QueueTestApplication;
import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.LockContentionListener;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.queue.producer.TransactionEnqueueDispatcher;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.QueuedPairService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.domain.QueueLane;
import com.jblink.ledger.service.domain.ServerOwnedFlags;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.SplitTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The hot-pair lane (04 §3.6, ticket 19) against {@code postgres:18} and {@code redis:8}. Ports
 * Jblink {@code internal/hotpairs/hotpairs_test.go} ({@code TestRecordContentionPromotesPair},
 * {@code TestHotPairLifecycle}, {@code TestAssignQueueLaneDefaultsToNormal}, {@code
 * TestResolveQueueLanePromotesOnlyAfterNormalDrain}) and {@code queue_enqueue_test.go} {@code
 * TestEnqueue_HotLaneRoutingAndLookup}. The pair TTL is 7 s here, to show it is used as given
 * (D-6).
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.queue.number-of-queues=" + HotLaneIT.PARTITIONS,
      "ledger.queue.hot-lane.enabled=true",
      "ledger.queue.hot-lane.pair-ttl=7s"
    })
@Import({LedgerContainersConfiguration.class, HotLaneIT.Meters.class})
class HotLaneIT {

  /**
   * More partitions than the other queue ITs use (4), and every source here hashes past them, so no
   * partition worker of another cached context applies these tasks behind the test's back.
   */
  static final int PARTITIONS = 9;

  @MockitoSpyBean HotPairs pairs;
  @Autowired QueuedPairService pending;
  @Autowired SplitTransactionService splits;
  @Autowired MetadataService metadata;
  @Autowired TransactionEnqueueDispatcher dispatcher;
  @Autowired DelayedQueue scheduledTransactionQueue;
  @Autowired LockContentionListener contention;
  @Autowired HotLaneProperties hotLane;
  @Autowired QueueProperties queue;
  @Autowired FailurePolicy failures;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired RedissonClient redisson;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  String ledger;

  @BeforeEach
  void freshPairs() {
    redisson.getKeys().deleteByPattern("ledger:hot:*");
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // TestRecordContentionPromotesPair, with ruling 9's keys and the TTL taken as a Duration.
  @Test
  void theThresholdOfLockFailuresMarksThePairPromoting() {
    String pair = HotPairs.pairKey("bln_a", "bln_b", "usd");

    assertThat(pairs.recordContention(pair).promoting()).isFalse();
    assertThat(pairs.recordContention(pair).promoting()).isFalse();
    HotPairs.Contention third = pairs.recordContention(pair);

    assertThat(pair).isEqualTo("bln_a|bln_b|USD");
    assertThat(third.count()).isEqualTo(3);
    assertThat(third.promoting()).isTrue();
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.PROMOTING);
    assertThat(ttl(HotPairs.contentionKey(pair))).isBetween(5_000L, 7_000L);
    assertThat(ttl(HotPairs.activityKey(pair))).isBetween(5_000L, 7_000L);
    assertThat(ttl(HotPairs.stateKey(pair))).isBetween(26_000L, 28_000L);
    assertThat(HotPairs.stateKey(pair)).isEqualTo("ledger:hot:state:bln_a|bln_b|USD");
  }

  // TestHotPairLifecycle.
  @Test
  void aPairMovesThroughItsLifecycleAndBackToNormal() {
    String pair = HotPairs.pairKey("bln_c", "bln_d", "USD");
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.NORMAL);

    pairs.activateHot(pair);
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.HOT);
    assertThat(pairs.hasRecentContention(pair)).isTrue();

    pairs.startCoolingDown(pair);
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.COOLING_DOWN);

    pairs.recordContention(pair);
    pairs.setNormal(pair);
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.NORMAL);
    assertThat(pairs.hasRecentContention(pair)).isFalse();
    assertThat(redisson.getKeys().countExists(HotPairs.contentionKey(pair))).isZero();
  }

  // Ticket 15's lock-contention hook feeds the pair's counter (ledger.hotpairs.contention.total).
  @Test
  void lockFailuresOfQueuedTasksCountAgainstTheirPair() {
    String src = source();
    String dst = balance();
    Transaction parent = queue(src, dst);
    TransactionTask task = taskOn(parent);

    double before = contentionCount();
    for (int i = 0; i < 3; i++) {
      contention.onLockContention(task);
    }

    String pair = HotPairs.pairKey(src, dst, "USD");
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.PROMOTING);
    assertThat(contentionCount()).isEqualTo(before + 3);
  }

  // TestAssignQueueLaneDefaultsToNormal.
  @Test
  void aNormalPairIsEnqueuedToItsPartition() {
    String src = source();
    Transaction parent = queue(src, balance());

    assertThat(laneOf(parent)).isEqualTo(Partitions.stream(Partitions.of(src, PARTITIONS)));
  }

  // TestResolveQueueLanePromotesOnlyAfterNormalDrain, then TestEnqueue_HotLaneRoutingAndLookup.
  @Test
  void aPromotingPairMovesToTheHotLaneOnlyOnceItsPartitionBacklogIsDone() {
    String src = source();
    String dst = balance();
    String pair = HotPairs.pairKey(src, dst, "USD");
    Transaction first = queue(src, dst);
    // Enqueued (after commit) before the pair heats up, so it sits on the partition.
    assertThat(laneOf(first)).isEqualTo(Partitions.stream(Partitions.of(src, PARTITIONS)));
    for (int i = 0; i < 3; i++) {
      pairs.recordContention(pair);
    }

    Transaction second = queue(src, dst);
    String partition = Partitions.stream(Partitions.of(src, PARTITIONS));
    assertThat(laneOf(second)).isEqualTo(partition);
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.PROMOTING);

    assertThat(processor.process(taskOn(first)).acknowledge()).isTrue();
    assertThat(processor.process(taskOn(second)).acknowledge()).isTrue();

    Transaction third = queue(src, dst);
    assertThat(laneOf(third)).isEqualTo(hotLane.queueName()).isEqualTo("ledger:q:txn:hot");
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.HOT);

    // While hot (contention recent), every new transaction of the pair takes the hot lane.
    Transaction fourth = queue(src, dst);
    assertThat(laneOf(fourth)).isEqualTo(hotLane.queueName());
  }

  // Cooling down: contention stopped, so the pair drains its hot backlog, then returns.
  @Test
  void aHotPairWithoutContentionCoolsDownThroughItsHotBacklog() {
    String src = source();
    String dst = balance();
    String pair = HotPairs.pairKey(src, dst, "USD");
    pairs.activateHot(pair);
    Transaction hot = queue(src, dst);
    assertThat(laneOf(hot)).isEqualTo(hotLane.queueName());
    redisson.getKeys().delete(HotPairs.activityKey(pair)); // contention stopped

    Transaction behind = queue(src, dst);
    assertThat(laneOf(behind)).isEqualTo(hotLane.queueName());
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.COOLING_DOWN);

    processor.process(taskOn(hot));
    processor.process(taskOn(behind));
    Transaction after = queue(src, dst);
    assertThat(laneOf(after)).isEqualTo(Partitions.stream(Partitions.of(src, PARTITIONS)));
    assertThat(pairs.state(pair)).isEqualTo(HotPairs.State.NORMAL);
  }

  // The hot lane has one consumer cluster-wide: the lease holder applies its tasks in order; a
  // second instance waits for the lease.
  @Test
  void theHotLaneIsConsumedByOneInstanceAtATime() {
    String src = source();
    String dst = balance();
    pairs.activateHot(HotPairs.pairKey(src, dst, "USD"));
    Transaction one = queue(src, dst);
    Transaction two = queue(src, dst);
    assertThat(laneOf(two)).isEqualTo(hotLane.queueName());

    HotLaneWorker a = worker("hot-a");
    HotLaneWorker b = worker("hot-b");
    try {
      a.start();
      await().atMost(Duration.ofSeconds(10)).until(a::holdsLane);
      b.start();
      b.tick();
      assertThat(b.holdsLane()).isFalse();
      assertThat(redisson.getLock(PartitionLeases.key(Partitions.HOT_LANE)).isLocked()).isTrue();
      assertThat(PartitionLeases.key(Partitions.HOT_LANE)).isEqualTo("ledger:lease:txn:hot");

      await()
          .atMost(Duration.ofSeconds(15))
          .until(() -> copyStatus(one) != null && copyStatus(two) != null);
      assertThat(copyStatus(one)).isEqualTo(TransactionStatus.APPLIED);
      assertThat(copyStatus(two)).isEqualTo(TransactionStatus.APPLIED);
      assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(200));
    } finally {
      a.stop();
      b.stop();
    }
  }

  // ---- Spec §8 "Choosing the lane for a new transaction": one test per state-table row. The lane
  // is chosen at accept, before the parent's INSERT, and saved as meta_data.queue_lane. "Pending"
  // counts only the QUEUED rows of the pair saved with the lane the row checks.

  // Row 1: normal -> normal, normal lane.
  @Test
  void rowNormalStaysNormalOnTheNormalLane() {
    Pair p = pair();

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("normal");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.NORMAL);
    assertThat(laneOf(t)).isEqualTo(p.partition());
  }

  // Row 2: promoting with normal jobs pending -> promoting, normal lane.
  @Test
  void rowPromotingWithNormalPendingStaysPromotingOnTheNormalLane() {
    Pair p = pair();
    queue(p.src, p.dst); // a pending normal job
    setState(p.key, "promoting");
    assertThat(pending.pendingOnPair(p.pair(), QueueLane.NORMAL)).isEqualTo(1);

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("normal");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.PROMOTING);
    assertThat(laneOf(t)).isEqualTo(p.partition());
  }

  // Row 3: promoting with no normal job pending -> hot (activity set), hot lane. A pending hot job
  // of the pair does not hold the promotion back: only the normal lane is checked.
  @Test
  void rowPromotingWithNoNormalPendingBecomesHotOnTheHotLane() {
    Pair p = pair();
    pairs.activateHot(p.key);
    queue(p.src, p.dst); // a pending hot job
    pairs.setNormal(p.key);
    setState(p.key, "promoting");
    assertThat(pending.pendingOnPair(p.pair(), QueueLane.HOT)).isEqualTo(1);
    assertThat(pending.pendingOnPair(p.pair(), QueueLane.NORMAL)).isZero();

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("hot");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.HOT);
    assertThat(pairs.hasRecentContention(p.key)).isTrue();
    assertThat(laneOf(t)).isEqualTo(hotLane.queueName());
  }

  // Row 4: hot with the activity key -> hot, hot lane.
  @Test
  void rowHotWithActivityStaysHotOnTheHotLane() {
    Pair p = pair();
    pairs.activateHot(p.key);

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("hot");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.HOT);
    assertThat(laneOf(t)).isEqualTo(hotLane.queueName());
  }

  // Row 5: hot, no activity, hot jobs pending -> cooling_down, hot lane.
  @Test
  void rowHotWithoutActivityAndHotPendingCoolsDownOnTheHotLane() {
    Pair p = pair();
    pairs.activateHot(p.key);
    queue(p.src, p.dst); // a pending hot job
    redisson.getKeys().delete(HotPairs.activityKey(p.key));

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("hot");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.COOLING_DOWN);
    assertThat(laneOf(t)).isEqualTo(hotLane.queueName());
  }

  // Row 6: hot, no activity, no hot job pending -> normal (all three keys deleted), normal lane.
  // A pending normal job does not count: only the hot lane is checked.
  @Test
  void rowHotWithoutActivityAndNoHotPendingReturnsToNormal() {
    Pair p = pair();
    queue(p.src, p.dst); // a pending normal job
    pairs.activateHot(p.key);
    pairs.recordContention(p.key);
    redisson.getKeys().delete(HotPairs.activityKey(p.key));
    assertThat(pending.pendingOnPair(p.pair(), QueueLane.NORMAL)).isEqualTo(1);
    assertThat(pending.pendingOnPair(p.pair(), QueueLane.HOT)).isZero();

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("normal");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.NORMAL);
    assertThat(
            redisson
                .getKeys()
                .countExists(
                    HotPairs.stateKey(p.key),
                    HotPairs.activityKey(p.key),
                    HotPairs.contentionKey(p.key)))
        .isZero();
    assertThat(laneOf(t)).isEqualTo(p.partition());
  }

  // Row 7: cooling_down with hot jobs pending -> cooling_down, hot lane.
  @Test
  void rowCoolingDownWithHotPendingStaysOnTheHotLane() {
    Pair p = pair();
    pairs.activateHot(p.key);
    queue(p.src, p.dst); // a pending hot job
    pairs.startCoolingDown(p.key);

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("hot");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.COOLING_DOWN);
    assertThat(laneOf(t)).isEqualTo(hotLane.queueName());
  }

  // Row 8: cooling_down with no hot job pending -> normal, normal lane; a pending normal job does
  // not count.
  @Test
  void rowCoolingDownWithNoHotPendingReturnsToNormal() {
    Pair p = pair();
    queue(p.src, p.dst); // a pending normal job
    setState(p.key, "cooling_down");

    Transaction t = queue(p.src, p.dst);

    assertThat(laneSaved(t)).isEqualTo("normal");
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.NORMAL);
    assertThat(laneOf(t)).isEqualTo(p.partition());
  }

  // Spec §8: if Redis fails while choosing the lane, the normal lane is used and the transaction
  // is still accepted.
  @Test
  void aRedisFailureWhileChoosingTheLaneUsesTheNormalLaneAndStillAccepts() {
    Pair p = pair();
    doThrow(new org.redisson.client.RedisException("redis down")).when(pairs).state(p.key);

    Transaction t = queue(p.src, p.dst);

    assertThat(t.status()).isEqualTo(TransactionStatus.QUEUED);
    assertThat(laneSaved(t)).isEqualTo("normal");
    assertThat(laneOf(t)).isEqualTo(p.partition());
  }

  // The lane is saved on every leg of a queued split, each chosen for its own pair.
  @Test
  void theLaneIsSavedOnEverySplitLeg() {
    String src = source();
    String a = balance();
    String b = balance();
    pairs.activateHot(HotPairs.pairKey(src, a, "USD"));

    SplitTransaction split =
        as(() ->
            splits.record(
                new NewSplitTransaction(
                    request(src, "", Map.of()),
                    List.of(),
                    List.of(
                        new Distribution(a, "50%", "", ""), new Distribution(b, "left", "", "")))));

    Transaction legA = queries.get(split.destinations().getFirst().transactionId());
    Transaction legB = queries.get(split.destinations().get(1).transactionId());
    assertThat(laneSaved(legA)).isEqualTo("hot");
    assertThat(laneSaved(legB)).isEqualTo("normal");
    assertThat(laneOf(legA)).isEqualTo(hotLane.queueName());
    assertThat(laneOf(legB)).isEqualTo(Partitions.stream(Partitions.of(src, PARTITIONS)));
  }

  // queue_lane is server-owned: a caller's value is dropped at create and on a metadata update.
  @Test
  void aCallerSuppliedQueueLaneIsStripped() {
    Pair p = pair();

    Transaction t =
        as(() -> transactions.record(request(p.src, p.dst, Map.of("queue_lane", "hot", "k", "v"))));

    assertThat(laneSaved(t)).isEqualTo("normal");
    assertThat(t.metaData()).containsEntry("k", "v");
    assertThat(laneOf(t)).isEqualTo(p.partition());

    metadata.update(t.transactionId(), Map.of(ServerOwnedFlags.QUEUE_LANE, "hot", "x", "y"));

    Transaction updated = queries.get(t.transactionId());
    assertThat(updated.metaData())
        .containsEntry(ServerOwnedFlags.QUEUE_LANE, "normal")
        .containsEntry("x", "y");
  }

  // The dispatcher routes on the lane saved in the ENQUEUE payload, never deciding again; an event
  // written before the lane was saved (no queue_lane) goes to its partition.
  @Test
  void theDispatcherRoutesOnTheSavedLaneAndAnOldEventWithoutOneGoesToItsPartition() {
    Pair p = pair();
    pairs.activateHot(p.key); // the pair is hot now, but the saved lane decides
    String normalId = "txn_" + UUID.randomUUID();
    String oldId = "txn_" + UUID.randomUUID();
    String hotId = "txn_" + UUID.randomUUID();

    dispatcher.dispatch(event(normalId, p, "normal"));
    dispatcher.dispatch(event(oldId, p, null));
    pairs.setNormal(p.key); // and normal now, but this one was saved hot
    dispatcher.dispatch(event(hotId, p, "hot"));

    assertThat(entry(p.partition(), normalId)).isPresent();
    assertThat(entry(p.partition(), oldId)).isPresent();
    assertThat(entry(hotLane.queueName(), hotId)).isPresent();
    assertThat(pairs.state(p.key)).isEqualTo(HotPairs.State.NORMAL);
  }

  // ledger.hotpairs.lane.routed.total counts tasks put on a stream, not lane choices: choosing a
  // lane for a request that is then refused counts nothing.
  @Test
  void onlyATaskPutOnItsStreamCountsAsRouted() {
    Pair p = pair();
    MeterRegistry own = new SimpleMeterRegistry();
    HotPairRouter router = new HotPairRouter(pairs, pending, hotLane, own);
    TransactionEnqueueDispatcher counted =
        new TransactionEnqueueDispatcher(
            redisson, PARTITIONS, own, scheduledTransactionQueue, router);

    assertThat(router.resolve(p.src, "bln_unknown", "USD")).isEqualTo(QueueLane.NORMAL);
    pairs.activateHot(p.key);
    assertThat(router.resolve(p.src, p.dst, "USD")).isEqualTo(QueueLane.HOT);
    assertThat(routed(own, "normal")).isZero();
    assertThat(routed(own, "hot")).isZero();

    counted.dispatch(event("txn_" + UUID.randomUUID(), p, "normal"));
    assertThat(routed(own, "normal")).isEqualTo(1);
    assertThat(routed(own, "hot")).isZero();

    counted.dispatch(event("txn_" + UUID.randomUUID(), p, "hot"));
    assertThat(routed(own, "normal")).isEqualTo(1);
    assertThat(routed(own, "hot")).isEqualTo(1);
  }

  // ADR 0008: a pair may have tasks on both lanes at once. Which of two competing debits wins is
  // then open, but with funds for one only one is applied and the other is rejected.
  @Test
  void aPairOnBothLanesNeverSpendsMoreThanItsFunds() {
    Pair p = pair();
    as(() -> transactions.record(request(balance(), p.src, true, true))); // funds for one
    Transaction normal = as(() -> transactions.record(request(p.src, p.dst, false, false)));
    pairs.activateHot(p.key);
    Transaction hot = as(() -> transactions.record(request(p.src, p.dst, false, false)));
    assertThat(laneOf(normal)).isEqualTo(p.partition());
    assertThat(laneOf(hot)).isEqualTo(hotLane.queueName());

    PartitionWorker partitions =
        new PartitionWorker(
            redisson,
            processor,
            failures,
            queue,
            "both-lanes",
            Clock.systemUTC(),
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP);
    HotLaneWorker lane = worker("both-lanes-hot");
    try {
      partitions.start();
      lane.start();

      await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> copyStatus(normal) != null && copyStatus(hot) != null);
    } finally {
      lane.stop();
      partitions.stop();
    }

    assertThat(List.of(copyStatus(normal), copyStatus(hot)))
        .containsExactlyInAnyOrder(TransactionStatus.APPLIED, TransactionStatus.REJECTED);
    assertThat(balances.get(p.src, false).balance()).isEqualTo(BigInteger.ZERO);
    assertThat(balances.get(p.dst, false).balance()).isEqualTo(BigInteger.valueOf(100));
  }

  private static double routed(MeterRegistry registry, String lane) {
    var counter = registry.find(HotPairRouter.ROUTED_METRIC).tag("lane", lane).counter();
    return counter == null ? 0 : counter.count();
  }

  private OutboxEvent event(String parentId, Pair p, @Nullable String lane) {
    Map<String, Object> payload =
        new LinkedHashMap<>(
            new TransactionTask("txn_" + UUID.randomUUID(), parentId, Instant.now(), 0, null)
                .toFields());
    payload.put(TransactionTask.ATTEMPT, 0);
    payload.put("source_balance_id", p.src);
    payload.put("destination_balance_id", p.dst);
    payload.put("currency", "USD");
    if (lane != null) {
      payload.put("queue_lane", lane);
    }
    return new OutboxEvent(
        1L, OutboxEventType.ENQUEUE, "balance", p.src, parentId, payload, 0, 5, Instant.now());
  }

  private record Pair(String src, String dst, String key) {
    QueuedPairService.Pair pair() {
      return new QueuedPairService.Pair(src, dst, "USD");
    }

    String partition() {
      return Partitions.stream(Partitions.of(src, PARTITIONS));
    }
  }

  private Pair pair() {
    String src = source();
    String dst = balance();
    return new Pair(src, dst, HotPairs.pairKey(src, dst, "USD"));
  }

  private void setState(String pairKey, String state) {
    redisson.getBucket(HotPairs.stateKey(pairKey), StringCodec.INSTANCE).set(state);
  }

  /** {@code meta_data.queue_lane} as stored. */
  private @Nullable Object laneSaved(Transaction t) {
    return queries.get(t.transactionId()).metaData().get(ServerOwnedFlags.QUEUE_LANE);
  }

  private HotLaneWorker worker(String instance) {
    return new HotLaneWorker(
        redisson,
        processor,
        failures,
        queue,
        hotLane,
        instance,
        new SimpleMeterRegistry(),
        ObservationRegistry.NOOP);
  }

  private double contentionCount() {
    var counter = meters.find(HotPairContention.CONTENTION_METRIC).counter();
    return counter == null ? 0 : counter.count();
  }

  private long ttl(String key) {
    return redisson.getBucket(key, StringCodec.INSTANCE).remainTimeToLive();
  }

  /** The stream the task of {@code parent} was added to. */
  private String laneOf(Transaction parent) {
    return await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> findLane(parent.transactionId()), lane -> lane != null);
  }

  private TransactionTask taskOn(Transaction parent) {
    String lane = laneOf(parent);
    return TransactionTask.fromFields(entry(lane, parent.transactionId()).orElseThrow());
  }

  private @Nullable String findLane(String parentId) {
    for (int p = 0; p <= PARTITIONS; p++) {
      String stream = Partitions.stream(p);
      if (entry(stream, parentId).isPresent()) {
        return stream;
      }
    }
    return null;
  }

  private Optional<Map<String, String>> entry(String stream, String parentId) {
    Map<StreamMessageId, Map<String, String>> entries =
        redisson
            .<String, String>getStream(stream, StringCodec.INSTANCE)
            .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX));
    return entries.values().stream()
        .filter(e -> parentId.equals(e.get("parent_transaction_id")))
        .findFirst();
  }

  private @Nullable TransactionStatus copyStatus(Transaction parent) {
    try {
      return as(() -> queries.getByReference(parent.reference() + "_q")).status();
    } catch (RuntimeException e) {
      return null;
    }
  }

  private Transaction queue(String src, String dst) {
    return as(() -> transactions.record(request(src, dst, Map.of())));
  }

  private static NewTransaction request(String src, String dst, Map<String, Object> metaData) {
    return request(src, dst, true, false, metaData);
  }

  private static NewTransaction request(
      String src, String dst, boolean allowOverdraft, boolean skipQueue) {
    return request(src, dst, allowOverdraft, skipQueue, Map.of());
  }

  private static NewTransaction request(
      String src,
      String dst,
      boolean allowOverdraft,
      boolean skipQueue,
      Map<String, Object> metaData) {
    return new NewTransaction(
        new BigDecimal("1"),
        null,
        100,
        "ref_" + UUID.randomUUID(),
        "hot",
        "USD",
        src,
        dst,
        allowOverdraft,
        BigDecimal.ZERO,
        false,
        false,
        skipQueue,
        null,
        null,
        null,
        null,
        metaData);
  }

  /** A balance whose partition no other test context consumes. */
  private String source() {
    while (true) {
      String id = balance();
      if (Partitions.of(id, PARTITIONS) > 4) {
        return id;
      }
    }
  }

  private String balance() {
    return as(() -> balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return work.get();
  }
}
