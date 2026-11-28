package com.jblink.ledger.queue.hotlane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.LockContentionListener;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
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
      "ledger.tenancy.master-key-bcrypt-cost=4",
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

  @Autowired HotPairs pairs;
  @Autowired LockContentionListener contention;
  @Autowired HotLaneProperties hotLane;
  @Autowired QueueProperties queue;
  @Autowired FailurePolicy failures;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("hot", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // TestRecordContentionPromotesPair, with ruling 9's keys and the TTL taken as a Duration.
  @Test
  void theThresholdOfLockFailuresMarksThePairPromoting() {
    String pair = HotPairs.pairKey("bln_a", "bln_b", "usd");

    assertThat(pairs.recordContention(tenant, pair).promoting()).isFalse();
    assertThat(pairs.recordContention(tenant, pair).promoting()).isFalse();
    HotPairs.Contention third = pairs.recordContention(tenant, pair);

    assertThat(pair).isEqualTo("bln_a|bln_b|USD");
    assertThat(third.count()).isEqualTo(3);
    assertThat(third.promoting()).isTrue();
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.PROMOTING);
    assertThat(ttl(HotPairs.contentionKey(tenant, pair))).isBetween(5_000L, 7_000L);
    assertThat(ttl(HotPairs.activityKey(tenant, pair))).isBetween(5_000L, 7_000L);
    assertThat(ttl(HotPairs.stateKey(tenant, pair))).isBetween(26_000L, 28_000L);
    assertThat(HotPairs.stateKey(tenant, pair))
        .isEqualTo("ledger:" + tenant + ":hot:state:bln_a|bln_b|USD");
  }

  // TestHotPairLifecycle.
  @Test
  void aPairMovesThroughItsLifecycleAndBackToNormal() {
    String pair = HotPairs.pairKey("bln_c", "bln_d", "USD");
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.NORMAL);

    pairs.activateHot(tenant, pair);
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.HOT);
    assertThat(pairs.hasRecentContention(tenant, pair)).isTrue();

    pairs.startCoolingDown(tenant, pair);
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.COOLING_DOWN);

    pairs.recordContention(tenant, pair);
    pairs.setNormal(tenant, pair);
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.NORMAL);
    assertThat(pairs.hasRecentContention(tenant, pair)).isFalse();
    assertThat(redisson.getKeys().countExists(HotPairs.contentionKey(tenant, pair))).isZero();
  }

  // Ticket 15's lock-contention hook feeds the pair's counter (ledger.hotpairs.contention.total).
  @Test
  void lockFailuresOfQueuedTasksCountAgainstTheirPair() {
    String src = source();
    String dst = balance();
    Transaction parent = queue(src, dst);
    TransactionTask task = taskOn(parent);

    for (int i = 0; i < 3; i++) {
      contention.onLockContention(task);
    }

    String pair = HotPairs.pairKey(src, dst, "USD");
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.PROMOTING);
    assertThat(
            meters.get(HotPairContention.CONTENTION_METRIC).tag("tenant", tenant).counter().count())
        .isEqualTo(3);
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
      pairs.recordContention(tenant, pair);
    }

    Transaction second = queue(src, dst);
    String partition = Partitions.stream(Partitions.of(src, PARTITIONS));
    assertThat(laneOf(second)).isEqualTo(partition);
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.PROMOTING);

    assertThat(processor.process(taskOn(first)).acknowledge()).isTrue();
    assertThat(processor.process(taskOn(second)).acknowledge()).isTrue();
    double routed = routedHot();

    Transaction third = queue(src, dst);
    assertThat(laneOf(third)).isEqualTo(hotLane.queueName()).isEqualTo("ledger:q:txn:hot");
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.HOT);
    assertThat(routedHot()).isEqualTo(routed + 1);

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
    pairs.activateHot(tenant, pair);
    Transaction hot = queue(src, dst);
    assertThat(laneOf(hot)).isEqualTo(hotLane.queueName());
    redisson.getKeys().delete(HotPairs.activityKey(tenant, pair)); // contention stopped

    Transaction behind = queue(src, dst);
    assertThat(laneOf(behind)).isEqualTo(hotLane.queueName());
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.COOLING_DOWN);

    processor.process(taskOn(hot));
    processor.process(taskOn(behind));
    Transaction after = queue(src, dst);
    assertThat(laneOf(after)).isEqualTo(Partitions.stream(Partitions.of(src, PARTITIONS)));
    assertThat(pairs.state(tenant, pair)).isEqualTo(HotPairs.State.NORMAL);
  }

  // The hot lane has one consumer cluster-wide: the lease holder applies its tasks in order; a
  // second instance waits for the lease.
  @Test
  void theHotLaneIsConsumedByOneInstanceAtATime() {
    String src = source();
    String dst = balance();
    pairs.activateHot(tenant, HotPairs.pairKey(src, dst, "USD"));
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

  private double routedHot() {
    var counter = meters.find(HotPairRouter.ROUTED_METRIC).tag("tenant", tenant).counter();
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
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal("1"),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "hot",
                "USD",
                src,
                dst,
                true,
                BigDecimal.ZERO,
                false,
                false,
                false,
                null,
                null,
                null,
                null,
                Map.of())));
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
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
