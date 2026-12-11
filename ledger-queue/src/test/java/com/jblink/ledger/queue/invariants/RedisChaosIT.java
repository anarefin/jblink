package com.jblink.ledger.queue.invariants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.queue.scheduler.LeaderElectedJob;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.MutableClock;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

/**
 * Jledger 08 chaos (spec Phase 2 item 5), extending the Toxiproxy setup of {@code
 * OutboxRedisOutageIT} and {@code RedisRestartRecoveryIT}: Redis is killed, or partitioned away,
 * while concurrent sync, queued and inflight posts are in flight. Posts that needed Redis fail
 * (availability); once Redis is back the outbox, the worker and recovery finish the queued ones,
 * and every invariant holds.
 */
@Tag("chaos")
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=4",
      // A lock taken just as Redis went away is orphaned until its lease ends: keep that short.
      "ledger.transaction.lock-duration=3s",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.queue.worker.visibility-timeout=2s",
      "ledger.queue.worker.shutdown-timeout=5s",
      "ledger.queue.retry-base-delay=100ms",
      "ledger.queue.retry-max-delay=500ms",
      "ledger.outbox.poll-interval=200ms",
      "ledger.outbox.backoff-base=200ms",
      "ledger.outbox.backoff-max=1s",
      "ledger.outbox.max-attempts=100",
      // Recovery is ticked by the test, after the clock passes the stuck threshold.
      "ledger.recovery.interval=1h",
      "ledger.recovery.sweep-interval=1h"
    })
@Import(RedisChaosIT.Fixtures.class)
@DirtiesContext
class RedisChaosIT {

  static final Network NETWORK = Network.newNetwork();
  static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8")
          .withNetwork(NETWORK)
          .withNetworkAliases("redis")
          .withExposedPorts(6379);
  static final ToxiproxyContainer TOXIPROXY =
      new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.12.0").withNetwork(NETWORK);
  static final Proxy PROXY;

  /** Longer than Redisson's retry budget (timeout x attempts), so posts really fail. */
  static final long OUTAGE_MS = 5000;

  static {
    LedgerContainers.startAndMigrate();
    REDIS.start();
    TOXIPROXY.start();
    try {
      PROXY =
          new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort())
              .createProxy("redis", "0.0.0.0:8666", "redis:6379");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", LedgerContainers::jdbcUrl);
    registry.add("spring.datasource.username", () -> LedgerContainers.APP_USER);
    registry.add("spring.datasource.password", () -> LedgerContainers.APP_PASSWORD);
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "12");
    registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
    registry.add("ledger.datasource.admin.maximum-pool-size", () -> "2");
    registry.add("ledger.datasource.admin.username", () -> LedgerContainers.ADMIN_USER);
    registry.add("ledger.datasource.admin.password", () -> LedgerContainers.ADMIN_PASSWORD);
    registry.add(
        "spring.data.redis.url",
        () -> "redis://%s:%d".formatted(TOXIPROXY.getHost(), TOXIPROXY.getMappedPort(8666)));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Fixtures {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }

    /** Commands against a dead Redis fail within about a second, then reconnect. */
    @Bean
    RedissonAutoConfigurationCustomizer fastFailingRedis() {
      return config ->
          config.useSingleServer().setTimeout(1000).setConnectTimeout(1000).setRetryAttempts(1);
    }
  }

  @AfterAll
  static void stop() {
    TOXIPROXY.stop();
    REDIS.stop();
    NETWORK.close();
  }

  @Autowired ApplicationContext ctx;
  @Autowired RedissonClient redisson;
  @Autowired MutableClock clock;

  @Autowired
  @Qualifier("recoveryJob")
  LeaderElectedJob recoveryJob;

  @Autowired
  @Qualifier("sweeperJob")
  LeaderElectedJob sweeperJob;

  @BeforeEach
  void clockNow() throws IOException {
    clock.set(Instant.now());
    PROXY.enable();
  }

  @Test
  void redisKilledMidPostCostsAvailabilityButNotCorrectness() throws Exception {
    LedgerScenario s = new LedgerScenario(ctx, "redis-killed", 4, 5_000);

    runLoadWithChaos(
        s,
        () -> {
          String id = REDIS.getContainerId();
          REDIS.getDockerClient().killContainerCmd(id).exec(); // SIGKILL: no snapshot, tasks lost
          assertRedisUnreachable();
          sleep(OUTAGE_MS);
          REDIS.getDockerClient().startContainerCmd(id).exec();
        });
    awaitRedis();
    recoverLostTasks(s);

    s.checker().assertHolds();
  }

  @Test
  void redisPartitionedMidPostCostsAvailabilityButNotCorrectness() throws Exception {
    LedgerScenario s = new LedgerScenario(ctx, "redis-partitioned", 4, 5_000);

    runLoadWithChaos(
        s,
        () -> {
          try {
            PROXY.disable();
            assertRedisUnreachable();
            sleep(OUTAGE_MS);
            PROXY.enable();
          } catch (IOException e) {
            throw new IllegalStateException(e);
          }
        });
    awaitRedis();
    recoverLostTasks(s);

    s.checker().assertHolds();
  }

  /**
   * Four threads post a mix of sync transfers, queued transfers and holds (commit or void) while
   * {@code chaos} runs once a few posts have gone through.
   */
  private void runLoadWithChaos(LedgerScenario s, Runnable chaos) throws Exception {
    AtomicInteger posted = new AtomicInteger();
    AtomicInteger failed = new AtomicInteger();
    AtomicBoolean chaosOver = new AtomicBoolean();
    try (ExecutorService pool = Executors.newFixedThreadPool(5)) {
      List<Future<?>> load = new ArrayList<>();
      for (int t = 0; t < 4; t++) {
        int lane = t;
        load.add(
            pool.submit(() -> {
              // Posts keep coming until the outage is over, and a few more after it.
              int after = 0;
              for (int i = 0; after < 5; i++) {
                if (chaosOver.get()) {
                  after++;
                }
                String from = s.accounts.get((lane + i) % 4);
                String to = s.accounts.get((lane + i + 1 + i % 3) % 4);
                try {
                  switch (i % 3) {
                    case 0 -> s.sync(from, to, 1 + i % 50, false);
                    case 1 -> s.queued(from, to, 1 + i % 50);
                    default -> {
                      Transaction hold = s.hold(from, to, 10 + i % 50);
                      s.settle(
                          hold.transactionId(),
                          i % 2 == 0 ? InflightAction.COMMIT : InflightAction.VOID,
                          null,
                          null);
                    }
                  }
                  posted.incrementAndGet();
                } catch (RuntimeException unavailable) {
                  failed.incrementAndGet();
                }
                sleep(50);
              }
            }));
      }
      await().atMost(Duration.ofSeconds(20)).until(() -> posted.get() >= 8);
      try {
        pool.submit(chaos).get();
      } finally {
        chaosOver.set(true);
      }
      for (Future<?> f : load) {
        f.get();
      }
    }
    assertThat(posted.get()).as("posts accepted around the outage").isGreaterThan(8);
    // Posts that needed Redis during the outage either failed or waited for it (availability).
  }

  /** The outage is real: a command from the application's own client cannot complete. */
  private void assertRedisUnreachable() {
    assertThatThrownBy(() ->
            redisson
                .getBucket("ledger:probe", StringCodec.INSTANCE)
                .setAsync("outage")
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS))
        .isInstanceOfAny(ExecutionException.class, TimeoutException.class);
  }

  private void awaitRedis() {
    await()
        .atMost(Duration.ofSeconds(30))
        .ignoreExceptions()
        .until(() -> {
          redisson.getBucket("ledger:probe", StringCodec.INSTANCE).set("ok");
          return true;
        });
  }

  /**
   * Queued rows whose task Redis lost are re-driven by recovery once they are older than the stuck
   * threshold; the clock is moved instead of waiting.
   */
  private void recoverLostTasks(LedgerScenario s) {
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> {
          if (s.unsettledQueuedParents() == 0) {
            return true;
          }
          clock.advance(Duration.ofHours(3));
          recoveryJob.tick();
          sweeperJob.tick();
          return false;
        });
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
