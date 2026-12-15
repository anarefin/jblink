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
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

/**
 * The all-or-nothing balance lock (04 §2; ADR 0007) against {@code redis:8}: sorted distinct keys,
 * {@code SET NX PX} in one script per attempt, partial grabs undone, capped jittered backoff within
 * the wait, and a compare-and-delete release that a cancelled caller still runs.
 */
class RedisBalanceLockerIT {

  static RedissonClient redisson;
  static SimpleMeterRegistry meters = new SimpleMeterRegistry();
  static RedisBalanceLocker locker;

  @BeforeAll
  static void start() {
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    redisson = Redisson.create(config);
    locker = new RedisBalanceLocker(redisson, meters);
  }

  @AfterAll
  static void stop() {
    redisson.shutdown();
  }

  private static String key() {
    return "ledger:t:lock:balance:" + UUID.randomUUID();
  }

  private static RBucket<String> bucket(String key) {
    return redisson.getBucket(key, StringCodec.INSTANCE);
  }

  private static double lost() {
    return meters.counter(RedisBalanceLocker.RELEASE_LOST_METRIC).count();
  }

  // Spec §4: B, A, A is taken as A then B, once each, all with the same token.
  @Test
  void keysAreTakenSortedAndOnceEachAndReleasedTogether() throws Exception {
    String a = "ledger:t:lock:balance:a-" + UUID.randomUUID();
    String b = "ledger:t:lock:balance:b-" + UUID.randomUUID();

    BalanceLocker.Held held =
        locker.tryAcquire(List.of(b, a, a), Duration.ofSeconds(1), Duration.ofMinutes(1));

    assertThat(held).isNotNull();
    assertThat(RedisBalanceLocker.normalise(List.of(b, a, a, ""))).containsExactly(a, b);
    String token = bucket(a).get();
    assertThat(token).isNotBlank().isEqualTo(bucket(b).get());
    assertThat(bucket(a).remainTimeToLive()).isPositive();
    held.close();
    assertThat(bucket(a).isExists()).isFalse();
    assertThat(bucket(b).isExists()).isFalse();
  }

  @Test
  void heldKeysAreExclusiveUntilReleased() throws Exception {
    String a = key();
    String b = key();
    BalanceLocker.Held held =
        locker.tryAcquire(List.of(a, b), Duration.ofSeconds(1), Duration.ofMinutes(1));
    assertThat(held).isNotNull();

    assertThat(locker.tryAcquire(List.of(b), Duration.ofMillis(200), Duration.ofMinutes(1)))
        .isNull();
    held.close();
    BalanceLocker.Held after =
        locker.tryAcquire(List.of(a, b), Duration.ofMillis(200), Duration.ofMinutes(1));
    assertThat(after).isNotNull();
    after.close();
  }

  // Spec §4: with B held elsewhere, the attempt that took A gives it back.
  @Test
  void aFailedAttemptReleasesTheKeysItTook() throws Exception {
    String a = "ledger:t:lock:balance:a-" + UUID.randomUUID();
    String b = "ledger:t:lock:balance:b-" + UUID.randomUUID();
    bucket(b).set("someone-else", Duration.ofMinutes(1));

    assertThat(locker.tryAcquire(List.of(a, b), Duration.ofMillis(150), Duration.ofMinutes(1)))
        .isNull();

    assertThat(bucket(a).isExists()).isFalse();
    assertThat(bucket(b).get()).isEqualTo("someone-else");
    bucket(b).delete();
  }

  // Review fix: a script resent after a client timeout finds its own token; it counts the key as
  // taken (renewing the lease) instead of mistaking it for someone else's and orphaning it.
  @Test
  void theAcquireScriptTreatsItsOwnTokenAsTaken() {
    String a = "ledger:t:lock:balance:a-" + UUID.randomUUID();
    String b = "ledger:t:lock:balance:b-" + UUID.randomUUID();
    List<Object> keys = List.of(a, b);
    org.redisson.api.RScript script = redisson.getScript(StringCodec.INSTANCE);

    Long first =
        script.eval(
            org.redisson.api.RScript.Mode.READ_WRITE,
            RedisBalanceLocker.ACQUIRE,
            org.redisson.api.RScript.ReturnType.LONG,
            keys,
            "tok",
            "60000");
    Long resent =
        script.eval(
            org.redisson.api.RScript.Mode.READ_WRITE,
            RedisBalanceLocker.ACQUIRE,
            org.redisson.api.RScript.ReturnType.LONG,
            keys,
            "tok",
            "60000");

    assertThat(first).isZero();
    assertThat(resent).isZero();
    assertThat(bucket(a).get()).isEqualTo("tok");
    assertThat(bucket(b).get()).isEqualTo("tok");
    bucket(a).delete();
    bucket(b).delete();
  }

  // Spec §4: a request whose thread is interrupted (cancelled) still releases its keys.
  @Test
  void anInterruptedThreadStillReleases() throws Exception {
    String a = key();
    String b = key();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread t =
        Thread.ofVirtual()
            .start(() -> {
              try {
                BalanceLocker.Held held =
                    locker.tryAcquire(List.of(a, b), Duration.ofSeconds(1), Duration.ofMinutes(1));
                Thread.currentThread().interrupt();
                held.close();
              } catch (Throwable e) {
                failure.set(e);
              }
            });
    t.join();

    assertThat(failure.get()).isNull();
    assertThat(bucket(a).isExists()).isFalse();
    assertThat(bucket(b).isExists()).isFalse();
  }

  // An interrupt while waiting ends the wait with InterruptedException and leaves nothing held.
  @Test
  void anInterruptWhileWaitingThrowsAndHoldsNothing() throws Exception {
    String a = key();
    String b = key();
    bucket(b).set("someone-else", Duration.ofMinutes(1));
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread t =
        Thread.ofVirtual()
            .start(() -> {
              try {
                locker.tryAcquire(List.of(a, b), Duration.ofSeconds(10), Duration.ofMinutes(1));
              } catch (Throwable e) {
                failure.set(e);
              }
            });
    Thread.sleep(100);
    t.interrupt();
    t.join(Duration.ofSeconds(5));

    assertThat(failure.get()).isInstanceOf(InterruptedException.class);
    assertThat(bucket(a).isExists()).isFalse();
    bucket(b).delete();
  }

  // Spec §4: a key whose lease ran out and that another caller took survives the first unlock.
  @Test
  void aKeyTakenOverByAnotherTokenSurvivesTheFirstOwnersRelease() throws Exception {
    String a = key();
    double lostBefore = lost();
    BalanceLocker.Held held = locker.tryAcquire(List.of(a), Duration.ZERO, Duration.ofMinutes(1));
    assertThat(held).isNotNull();
    bucket(a).set("new-owner", Duration.ofMinutes(1));

    assertThatCode(held::close).doesNotThrowAnyException();

    assertThat(bucket(a).get()).isEqualTo("new-owner");
    assertThat(lost()).isEqualTo(lostBefore + 1);
    bucket(a).delete();
  }

  @Test
  void releasingAnExpiredLeaseIsCountedAndNeverThrows() throws Exception {
    double lostBefore = lost();
    BalanceLocker.Held held =
        locker.tryAcquire(List.of(key(), key()), Duration.ZERO, Duration.ofMillis(100));
    assertThat(held).isNotNull();
    Thread.sleep(300);

    assertThatCode(held::close).doesNotThrowAnyException();
    assertThat(lost()).isEqualTo(lostBefore + 2);
  }

  // Spec §4: the backoff never sleeps past the deadline; a held key times out at about the wait.
  @Test
  void aHeldKeyTimesOutWithinTheWait() throws Exception {
    String a = key();
    bucket(a).set("someone-else", Duration.ofMinutes(1));

    long started = System.nanoTime();
    BalanceLocker.Held held =
        locker.tryAcquire(List.of(a), Duration.ofSeconds(3), Duration.ofMinutes(1));
    Duration took = Duration.ofNanos(System.nanoTime() - started);

    assertThat(held).isNull();
    assertThat(took).isBetween(Duration.ofMillis(2_900), Duration.ofMillis(3_300));
    bucket(a).delete();
  }

  // ADR 0007: a key still held as an old Redisson lock (a hash) answers WRONGTYPE; it is held.
  @Test
  void anOldRedissonLockKeyCountsAsHeld() throws Exception {
    String a = key();
    String b = key();
    redisson.getMap(b, StringCodec.INSTANCE).put("old-owner:1", "1");

    assertThat(locker.tryAcquire(List.of(a, b), Duration.ofMillis(100), Duration.ofMinutes(1)))
        .isNull();
    assertThat(bucket(a).isExists()).isFalse();
    assertThat(redisson.getMap(b, StringCodec.INSTANCE).isExists()).isTrue();

    // Its release (were the hash to appear after acquiring) is counted as lost, never thrown.
    BalanceLocker.Held held = locker.tryAcquire(List.of(a), Duration.ZERO, Duration.ofMinutes(1));
    assertThat(held).isNotNull();
    redisson.getKeys().delete(a);
    redisson.getMap(a, StringCodec.INSTANCE).put("old-owner:1", "1");
    double lostBefore = lost();
    assertThatCode(held::close).doesNotThrowAnyException();
    assertThat(lost()).isEqualTo(lostBefore + 1);
    redisson.getKeys().delete(a, b);
  }

  @Test
  void anEmptyKeyListIsHeldAtOnce() throws Exception {
    BalanceLocker.Held held = locker.tryAcquire(List.of(), Duration.ZERO, Duration.ofMinutes(1));
    assertThat(held).isNotNull();
    held.close();
  }

  // Two callers racing for crossing keys both finish: sorted order rules out a deadlock.
  @Test
  void crossingCallersBothGetTheirLocks() throws Exception {
    String a = key();
    String b = key();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<CompletableFuture<Boolean>> runs =
          java.util.stream.IntStream.range(0, 20)
              .mapToObj(i ->
                  CompletableFuture.supplyAsync(
                      () -> {
                        try {
                          BalanceLocker.Held h =
                              locker.tryAcquire(
                                  i % 2 == 0 ? List.of(a, b) : List.of(b, a),
                                  Duration.ofSeconds(3),
                                  Duration.ofSeconds(10));
                          if (h == null) {
                            return false;
                          }
                          Thread.sleep(5);
                          h.close();
                          return true;
                        } catch (InterruptedException e) {
                          throw new IllegalStateException(e);
                        }
                      },
                      pool))
              .toList();
      for (CompletableFuture<Boolean> run : runs) {
        assertThat(run.get()).isTrue();
      }
    }
  }
}
