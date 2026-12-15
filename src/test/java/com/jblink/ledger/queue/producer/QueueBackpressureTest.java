package com.jblink.ledger.queue.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.queue.config.BackpressureProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Jblink {@code queue_backpressure_test.go} (04 §7). */
class QueueBackpressureTest {

  final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  final AtomicLong nanos = new AtomicLong();

  static BackpressureProperties enabled(long maxPending) {
    return new BackpressureProperties(true, 85, maxPending, Duration.ofMillis(500));
  }

  RedisQueueBackpressure backpressure(
      BackpressureProperties properties,
      RedisQueueBackpressure.MemoryProbe memory,
      RedisQueueBackpressure.PendingCounter pending) {
    return new RedisQueueBackpressure(properties, memory, pending, meters, nanos::get);
  }

  @Test
  void testParseRedisMemoryInfo() {
    String raw =
        """
        # Memory
        used_memory:9000000
        used_memory_human:8.58M
        maxmemory:10000000
        maxmemory_human:9.54M
        """;
    RedisMemoryInfo snap = RedisMemoryInfo.parse(raw);
    assertThat(snap.usedBytes()).isEqualTo(9_000_000L);
    assertThat(snap.maxBytes()).isEqualTo(10_000_000L);
    assertThat(snap.reaches(90)).isTrue();
    assertThat(snap.reaches(91)).isFalse();
    assertThat(RedisMemoryInfo.parse("used_memory:5\r\nmaxmemory:0\r\n").reaches(1)).isFalse();
  }

  @Test
  void testEvaluateBackpressureRejectsHighMemory() {
    RedisQueueBackpressure bp =
        backpressure(
            enabled(0),
            () -> RedisMemoryInfo.parse("used_memory:9000000\r\nmaxmemory:10000000\r\n"),
            () -> 0);
    assertThat(bp.evaluate()).isTrue();
  }

  @Test
  void testEvaluateBackpressureAllowsHealthyMemory() {
    RedisQueueBackpressure bp =
        backpressure(
            enabled(0),
            () -> RedisMemoryInfo.parse("used_memory:5000000\r\nmaxmemory:10000000\r\n"),
            () -> 0);
    assertThat(bp.evaluate()).isFalse();
  }

  @Test
  void testAssertEnqueueAllowedDisabled() {
    RedisQueueBackpressure bp =
        backpressure(
            new BackpressureProperties(false, 85, 0, Duration.ofMillis(500)),
            () -> {
              throw new AssertionError("not checked when disabled");
            },
            () -> 0);
    assertThatCode(bp::assertEnqueueAllowed).doesNotThrowAnyException();
  }

  @Test
  void deepQueuesAreRefusedOnlyWithAPendingLimit() {
    RedisMemoryInfo healthy = new RedisMemoryInfo(1, 100);
    assertThat(backpressure(enabled(10), () -> healthy, () -> 10).evaluate()).isTrue();
    assertThat(backpressure(enabled(10), () -> healthy, () -> 9).evaluate()).isFalse();
    assertThat(backpressure(enabled(0), () -> healthy, () -> 1_000_000).evaluate()).isFalse();
  }

  @Test
  void aRefusalIs503QueueBackpressureAndIsCounted() {
    RedisQueueBackpressure bp =
        backpressure(enabled(0), () -> new RedisMemoryInfo(95, 100), () -> 0);

    assertThatThrownBy(bp::assertEnqueueAllowed)
        .isInstanceOfSatisfying(
            ServiceUnavailableException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE);
              assertThat(e.code().status()).isEqualTo(503);
            });
    assertThat(
            meters
                .find(RedisQueueBackpressure.REJECTED_METRIC)
                .tag("queue", "ledger:q:txn")
                .counter()
                .count())
        .isEqualTo(1);
  }

  @Test
  void theVerdictIsCachedForTheCheckInterval() {
    AtomicInteger probes = new AtomicInteger();
    RedisQueueBackpressure bp =
        backpressure(
            enabled(0),
            () -> {
              probes.incrementAndGet();
              return new RedisMemoryInfo(1, 100);
            },
            () -> 0);

    bp.assertEnqueueAllowed();
    nanos.addAndGet(Duration.ofMillis(499).toNanos());
    bp.assertEnqueueAllowed();
    assertThat(probes).hasValue(1);
    nanos.addAndGet(Duration.ofMillis(2).toNanos());
    bp.assertEnqueueAllowed();
    assertThat(probes).hasValue(2);
  }

  @Test
  void aFailingCheckFailsOpenAndIsCounted() {
    RedisQueueBackpressure bp =
        backpressure(
            enabled(0),
            () -> {
              throw new IllegalStateException("redis down");
            },
            () -> 0);

    assertThatCode(bp::assertEnqueueAllowed).doesNotThrowAnyException();
    assertThat(meters.find(RedisQueueBackpressure.CHECK_ERRORS_METRIC).counter().count())
        .isEqualTo(1);
  }
}
