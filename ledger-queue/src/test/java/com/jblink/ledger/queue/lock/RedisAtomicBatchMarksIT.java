package com.jblink.ledger.queue.lock;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.time.Duration;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

/** BK-6 against {@code redis:8}: a tracked batch completes once, and never after it failed. */
class RedisAtomicBatchMarksIT {

  static RedissonClient redisson;
  static RedisAtomicBatchMarks marks;

  @BeforeAll
  static void start() {
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    redisson = Redisson.create(config);
    marks = new RedisAtomicBatchMarks(redisson, Duration.ofMinutes(5), java.time.Clock.systemUTC());
  }

  @AfterAll
  static void stop() {
    redisson.shutdown();
  }

  @Test
  void aTrackedBatchCompletesOnceWhenEveryItemIsRecordedAndEveryRowLanded() {
    String batch = "bulk_" + UUID.randomUUID();
    marks.track(batch, 3);
    marks.register(batch, List.of("txn_a"));
    marks.register(batch, List.of("txn_b", "txn_c"));

    assertThat(marks.landed(batch, "txn_a")).isEmpty();
    assertThat(marks.landed(batch, "txn_b")).isEmpty();
    assertThat(marks.landed(batch, "txn_c")).isEmpty(); // 2 of 3 items recorded
    marks.register(batch, List.of()); // a sync item
    assertThat(marks.landed(batch, null)).isEqualTo(OptionalInt.of(3));
    assertThat(marks.landed(batch, null)).isEmpty();
  }

  @Test
  void aFailedOrUntrackedBatchNeverCompletes() {
    String failed = "bulk_" + UUID.randomUUID();
    marks.track(failed, 1);
    marks.register(failed, List.of("txn_a"));
    marks.markFailed(failed);
    assertThat(marks.landed(failed, "txn_a")).isEmpty();

    String untracked = "bulk_" + UUID.randomUUID();
    marks.register(untracked, List.of("txn_a"));
    assertThat(marks.landed(untracked, "txn_a")).isEmpty();
    assertThat(redisson.getKeys().countExists("ledger:atomic-batch-pending:" + untracked)).isZero();
  }
}
