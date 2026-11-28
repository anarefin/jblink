package com.jblink.ledger.queue.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

/** 04 §2 against {@code redis:8}: all-or-nothing, bounded wait, explicit lease, quiet release. */
class RedissonBalanceLockerIT {

  static RedissonClient redisson;
  static SimpleMeterRegistry meters = new SimpleMeterRegistry();
  static BalanceLocker locker;

  @BeforeAll
  static void start() {
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    redisson = Redisson.create(config);
    locker = new RedissonBalanceLocker(redisson, meters);
  }

  @AfterAll
  static void stop() {
    redisson.shutdown();
  }

  private static List<String> keys() {
    return List.of(
        "ledger:t:lock:balance:" + UUID.randomUUID(), "ledger:t:lock:balance:" + UUID.randomUUID());
  }

  @Test
  void heldKeysAreExclusiveUntilReleasedAndAnotherCallerTimesOut() throws Exception {
    List<String> keys = keys();
    BalanceLocker.Held held = locker.tryAcquire(keys, Duration.ofSeconds(1), Duration.ofMinutes(1));
    assertThat(held).isNotNull();

    // Another thread (ownership is per thread) cannot get either key within its wait.
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      long started = System.nanoTime();
      BalanceLocker.Held other =
          CompletableFuture.supplyAsync(() -> acquire(List.of(keys.get(1))), pool).get();
      assertThat(other).isNull();
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));

      held.close();
      BalanceLocker.Held after = CompletableFuture.supplyAsync(() -> acquire(keys), pool).get();
      assertThat(after).isNotNull();
      CompletableFuture.runAsync(after::close, pool).get();
    }
  }

  @Test
  void releasingAnExpiredLeaseIsCountedAndNeverThrows() throws Exception {
    BalanceLocker.Held held = locker.tryAcquire(keys(), Duration.ZERO, Duration.ofMillis(200));
    assertThat(held).isNotNull();
    Thread.sleep(500);

    assertThatCode(held::close).doesNotThrowAnyException();
    assertThat(meters.counter(RedissonBalanceLocker.RELEASE_LOST_METRIC).count())
        .isGreaterThanOrEqualTo(1);
  }

  private static BalanceLocker.Held acquire(List<String> keys) {
    try {
      return locker.tryAcquire(keys, Duration.ofMillis(300), Duration.ofMinutes(1));
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
