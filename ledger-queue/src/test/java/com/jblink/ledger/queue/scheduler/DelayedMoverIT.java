package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.MutableClock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

/**
 * The delay ZSET and its leader-elected mover against {@code redis:8} (04 §3.1, §5; ADR 0001), on
 * an injected clock. Each mover "instance" has its own Redisson client.
 */
class DelayedMoverIT {

  static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

  final List<RedissonClient> clients = new ArrayList<>();
  final MutableClock clock = new MutableClock(T0);
  final MeterRegistry meters = new SimpleMeterRegistry();
  String zset;
  String target;
  RedissonClient redisson;

  @BeforeEach
  void freshKeys() {
    LedgerContainers.startAndMigrate();
    String run = UUID.randomUUID().toString();
    zset = "ledger:q:delayed-test:" + run;
    target = "ledger:q:delayed-target:" + run;
    redisson = client();
  }

  @AfterEach
  void shutdown() {
    clients.forEach(RedissonClient::shutdown);
  }

  @Test
  void anEntryIsNotMovedBeforeItsTimeAndIsMovedOnTheFirstTickAfter() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    DelayedMover mover = mover(redisson, queue);
    queue.schedule(
        target, Map.of("tenant_id", "ten_1", "transaction_id", "txn_1"), T0.plusSeconds(2));

    assertThat(mover.tick()).isZero();
    clock.set(T0.plusMillis(1999));
    assertThat(mover.tick()).isZero();
    assertThat(entries(target)).isEmpty();
    assertThat(queue.size()).isEqualTo(1);

    clock.set(T0.plusMillis(2000));
    assertThat(mover.tick()).isEqualTo(1);
    assertThat(entries(target))
        .containsExactly(Map.of("tenant_id", "ten_1", "transaction_id", "txn_1"));
    assertThat(queue.size()).isZero();
  }

  @Test
  void anEntryAlreadyDueMovesOnTheNextTick() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    queue.schedule(target, Map.of("transaction_id", "txn_past"), T0.minusSeconds(3600));

    assertThat(mover(redisson, queue).tick()).isEqualTo(1);
    assertThat(entries(target)).containsExactly(Map.of("transaction_id", "txn_past"));
  }

  @Test
  void entriesKeepTheirOwnTargetStream() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    String other = target + ":other";
    queue.schedule(target, Map.of("transaction_id", "txn_a"), T0);
    queue.schedule(other, Map.of("transaction_id", "txn_b"), T0);

    assertThat(mover(redisson, queue).tick()).isEqualTo(2);
    assertThat(entries(target)).containsExactly(Map.of("transaction_id", "txn_a"));
    assertThat(entries(other)).containsExactly(Map.of("transaction_id", "txn_b"));
  }

  @Test
  void schedulingTheSameEntryTwiceKeepsOne() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    Map<String, String> fields = new HashMap<>(Map.of("a", "1", "b", "2", "c", "3"));
    queue.schedule(target, fields, T0);
    queue.schedule(target, Map.of("c", "3", "b", "2", "a", "1"), T0);

    assertThat(queue.size()).isEqualTo(1);
  }

  @Test
  void aMalformedMemberIsSetAsideAndDoesNotBlockTheRest() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    redisson.getScoredSortedSet(zset, StringCodec.INSTANCE).add(0, "not json");
    queue.schedule(target, Map.of("transaction_id", "txn_ok"), T0);

    assertThat(mover(redisson, queue).tick()).isEqualTo(1);
    assertThat(entries(target)).containsExactly(Map.of("transaction_id", "txn_ok"));
    assertThat(queue.size()).isZero();
    assertThat(redisson.getList(zset + DelayedQueue.MALFORMED_SUFFIX, StringCodec.INSTANCE))
        .containsExactly("not json");
  }

  @Test
  void twoMoverInstancesNeverMoveAnEntryTwice() throws Exception {
    int count = 2000;
    DelayedQueue setup = new DelayedQueue(redisson, zset);
    for (int i = 0; i < count; i++) {
      setup.schedule(target, Map.of("transaction_id", "txn_" + i), T0.minusMillis(i));
    }
    List<DelayedMover> movers = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      RedissonClient c = client();
      movers.add(mover(c, new DelayedQueue(c, zset)));
    }

    CountDownLatch go = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> moved = new ArrayList<>();
      for (DelayedMover m : movers) {
        for (int t = 0; t < 4; t++) {
          moved.add(
              pool.submit(() -> {
                go.await();
                int total = 0;
                for (int k = 0; k < 20; k++) {
                  total += m.tick();
                }
                return total;
              }));
        }
      }
      go.countDown();
      int total = 0;
      for (Future<Integer> f : moved) {
        total += f.get();
      }
      assertThat(total).isEqualTo(count);
    }
    List<Map<String, String>> delivered = entries(target);
    assertThat(delivered).hasSize(count);
    assertThat(delivered.stream().map(e -> e.get("transaction_id")).distinct()).hasSize(count);
  }

  @Test
  void depthAndLagAreExported() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    DelayedMover mover = mover(redisson, queue);
    queue.schedule(target, Map.of("transaction_id", "txn_due"), T0.minusSeconds(5));
    queue.schedule(target, Map.of("transaction_id", "txn_later"), T0.plusSeconds(60));

    mover.refreshMetrics();
    assertThat(meters.get(DelayedMover.DEPTH_METRIC).tag("partition", "delayed").gauge().value())
        .isEqualTo(2);
    assertThat(meters.get(DelayedMover.LAG_METRIC).tag("queue", "delayed").gauge().value())
        .isEqualTo(5.0);

    mover.tick();
    assertThat(meters.get(DelayedMover.DEPTH_METRIC).tag("partition", "delayed").gauge().value())
        .isEqualTo(1);
    assertThat(meters.get(DelayedMover.LAG_METRIC).tag("queue", "delayed").gauge().value())
        .isZero();
  }

  @Test
  void theScheduleRunsWhileStartedAndStopsOnStop() {
    DelayedQueue queue = new DelayedQueue(redisson, zset);
    DelayedMover mover = mover(redisson, queue);
    queue.schedule(target, Map.of("transaction_id", "txn_bg"), T0);
    mover.start();
    try {
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(5))
          .until(() -> entries(target).size() == 1);
    } finally {
      mover.stop();
    }
    assertThat(mover.isRunning()).isFalse();
  }

  private DelayedMover mover(RedissonClient client, DelayedQueue queue) {
    return new DelayedMover(
        client,
        queue,
        "delayed",
        new DelayedQueueProperties(Duration.ofMillis(100), 100, Duration.ofSeconds(10)),
        clock,
        meters);
  }

  private List<Map<String, String>> entries(String stream) {
    RStream<String, String> s = redisson.getStream(stream, StringCodec.INSTANCE);
    return new ArrayList<>(
        s.range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX)).values());
  }

  private RedissonClient client() {
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    RedissonClient client = Redisson.create(config);
    clients.add(client);
    return client;
  }
}
