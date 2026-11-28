package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.queue.consumer.InflightTimerWorker;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionResult;
import com.jblink.ledger.service.model.InflightActionTask;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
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
 * Inflight timers on {@code redis:8} (04 §5; ticket 21): the dedup set cache, the distinct delay
 * ZSET and its mover onto {@code ledger:q:inflight-expiry}, and the consumers that run each due
 * timer and leave a retryable one for redelivery. Keys are per run; the clock is injected.
 */
class InflightTimerSchedulerIT {

  static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

  final MutableClock clock = new MutableClock(T0);
  final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  final List<AutoCloseable> closing = new ArrayList<>();
  RedissonClient redisson;
  String zset;
  String dedup;
  String stream;
  DelayedQueue queue;
  RedisInflightTimerScheduler scheduler;
  DelayedMover mover;

  @BeforeEach
  void keys() {
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    redisson = Redisson.create(config);
    String run = UUID.randomUUID().toString();
    zset = "ledger:q:inflight-delayed-test:" + run;
    dedup = "ledger:q:inflight-expiry:scheduled-test:" + run;
    stream = "ledger:q:inflight-expiry-test:" + run;
    queue = new DelayedQueue(redisson, zset);
    scheduler = new RedisInflightTimerScheduler(redisson, queue, dedup, stream, clock, meters);
    mover =
        new DelayedMover(
            redisson,
            queue,
            RedisInflightTimerScheduler.MOVER,
            new DelayedQueueProperties(Duration.ofMillis(100), 100, Duration.ofSeconds(10)),
            clock,
            meters);
  }

  @AfterEach
  void close() throws Exception {
    for (AutoCloseable c : closing) {
      c.close();
    }
    redisson.shutdown();
  }

  @Test
  void aTimerWaitsInItsOwnZsetUntilDueThenMovesToTheExpiryStream() {
    InflightTimer timer = timer("txn_1", InflightAction.VOID, T0.plusSeconds(30));

    assertThat(scheduler.schedule(timer)).isTrue();
    assertThat(mover.tick()).isZero();
    assertThat(queue.size()).isEqualTo(1);

    clock.set(T0.plusSeconds(30));
    assertThat(mover.tick()).isEqualTo(1);
    assertThat(entries()).containsExactly(timer.toFields());
  }

  // 04 §5: the same task id scheduled twice (an outbox redelivery) keeps one pending timer.
  @Test
  void aRepeatedScheduleKeepsOnePendingTimer() {
    InflightTimer timer = timer("txn_1", InflightAction.VOID, T0.plusSeconds(30));

    assertThat(scheduler.schedule(timer)).isTrue();
    assertThat(scheduler.schedule(timer)).isFalse();
    assertThat(scheduler.schedule(timer("txn_1", InflightAction.COMMIT, T0.plusSeconds(30))))
        .isTrue();

    assertThat(queue.size()).isEqualTo(2);
    clock.set(T0.plusSeconds(31));
    mover.tick();
    assertThat(entries())
        .extracting(f -> f.get("task_id"))
        .containsExactlyInAnyOrder("txn_1:expiry", "txn_1");
  }

  // Recovery (the sweeper, ticket 17): reschedule bypasses the dedup; a past date is due at once.
  @Test
  void aRescheduleBypassesTheDedupAndAPastDateIsDueAtOnce() {
    InflightTimer overdue = timer("txn_2", InflightAction.VOID, T0.minusSeconds(120));
    scheduler.schedule(overdue);
    mover.tick();
    assertThat(entries()).hasSize(1);

    scheduler.reschedule(overdue);
    mover.tick();

    assertThat(entries()).hasSize(2).allSatisfy(f -> assertThat(f).isEqualTo(overdue.toFields()));
  }

  // The consumers run each due timer; a retryable outcome is left pending and redelivered after
  // the visibility timeout, a final one acknowledged.
  @Test
  void theConsumersRunDueTimersAndRedeliverRetryableOnes() {
    List<InflightTimer> fired = new CopyOnWriteArrayList<>();
    AtomicInteger failuresLeft = new AtomicInteger(1);
    InflightTimerWorker worker =
        new InflightTimerWorker(
            redisson,
            stream,
            new RecordingInflight(fired, failuresLeft),
            "workers",
            "it",
            2,
            Duration.ofMillis(200),
            Duration.ofMillis(100),
            Duration.ofSeconds(2),
            meters);
    worker.start();
    closing.add(worker::stop);
    InflightTimer timer = timer("txn_3", InflightAction.COMMIT, T0);
    scheduler.schedule(timer);
    mover.tick();

    await().atMost(Duration.ofSeconds(10)).until(() -> fired.size() == 2);
    assertThat(fired).containsOnly(timer);
    await().atMost(Duration.ofSeconds(5)).until(() -> streamLength() == 0);
  }

  private long streamLength() {
    return redisson.getStream(stream, StringCodec.INSTANCE).size();
  }

  private InflightTimer timer(String id, InflightAction action, Instant due) {
    return new InflightTimer("tnt_a", id, action, due);
  }

  private List<Map<String, String>> entries() {
    RStream<String, String> s = redisson.getStream(stream, StringCodec.INSTANCE);
    return new ArrayList<>(
        s.range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX)).values());
  }

  /** Fails the first {@code failuresLeft} runs (retryable), then applies nothing. */
  record RecordingInflight(List<InflightTimer> fired, AtomicInteger failuresLeft)
      implements InflightService {

    @Override
    public InflightActionResult act(InflightActionRequest request) {
      throw new UnsupportedOperationException();
    }

    @Override
    public TaskOutcome runQueued(InflightActionTask task) {
      throw new UnsupportedOperationException();
    }

    @Override
    public TaskOutcome runTimer(InflightTimer timer) {
      fired.add(timer);
      return failuresLeft.getAndDecrement() > 0
          ? TaskOutcome.failed(new IllegalStateException("locked"))
          : TaskOutcome.alreadyProcessed();
    }
  }
}
