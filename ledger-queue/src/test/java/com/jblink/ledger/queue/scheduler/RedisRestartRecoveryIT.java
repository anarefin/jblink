package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.MutableClock;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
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
 * 10 §4 resilience: "Redis restart, then the sweeper and recovery re-drive" (CG-5; 04 §5, §6).
 * Queued and scheduled transfers are accepted and their tasks published, with no worker consuming;
 * then Redis is flushed and restarted, losing every task. Recovery replays the stuck QUEUED rows
 * and the sweeper re-enqueues the overdue SCHEDULED ones, and every parent ends with exactly one
 * queue copy, APPLIED. Redis sits behind Toxiproxy so its address survives the restart; the clock
 * is moved past the stuck threshold and the scheduled grace instead of waiting.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.queue.worker.visibility-timeout=2s",
      "ledger.queue.worker.shutdown-timeout=5s",
      "ledger.outbox.poll-interval=200ms",
      // Jobs are ticked by the test, not by their schedule.
      "ledger.recovery.interval=1h",
      "ledger.recovery.sweep-interval=1h"
    })
@Import(RedisRestartRecoveryIT.Fixtures.class)
@DirtiesContext
class RedisRestartRecoveryIT {

  static final Network NETWORK = Network.newNetwork();
  static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8")
          .withNetwork(NETWORK)
          .withNetworkAliases("redis")
          .withExposedPorts(6379);
  static final ToxiproxyContainer TOXIPROXY =
      new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.12.0").withNetwork(NETWORK);

  static {
    LedgerContainers.startAndMigrate();
    REDIS.start();
    TOXIPROXY.start();
    try {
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
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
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

    /** Commands fail fast while Redis restarts, then reconnect. */
    @Bean
    RedissonAutoConfigurationCustomizer fastFailingRedis() {
      return config ->
          config.useSingleServer().setTimeout(1000).setConnectTimeout(1000).setRetryAttempts(2);
    }
  }

  @AfterAll
  static void stop() {
    TOXIPROXY.stop();
    REDIS.stop();
    NETWORK.close();
  }

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;
  @Autowired MutableClock clock;
  @Autowired PartitionWorker worker;
  @Autowired List<DelayedMover> movers;

  @Autowired
  @Qualifier("recoveryJob")
  LeaderElectedJob recoveryJob;

  @Autowired
  @Qualifier("sweeperJob")
  LeaderElectedJob sweeperJob;

  String tenant = "";
  String ledger = "";

  @BeforeEach
  void tenant() {
    clock.set(Instant.now());
    tenant = tenants.create(NewTenant.named("restart", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void afterARedisRestartRecoveryAndTheSweeperReDriveEveryRowToExactlyOneQueueCopy()
      throws Exception {
    stopConsumers();
    String dst = balance();
    List<Transaction> parents = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      parents.add(as(() -> transactions.record(transfer("1", balance(), dst, null))));
    }
    Instant scheduledFor =
        clock.instant().plus(Duration.ofMinutes(1)).truncatedTo(ChronoUnit.SECONDS);
    for (int i = 0; i < 3; i++) {
      parents.add(as(() -> transactions.record(transfer("1", balance(), dst, scheduledFor))));
    }
    awaitAllPublished(parents.size());

    flushAndRestartRedis();
    clock.advance(Duration.ofHours(3));
    startConsumers();

    assertThat(recoveryJob.tick()).isTrue();
    assertThat(sweeperJob.tick()).isTrue();

    awaitExactlyOneAppliedCopyEach(parents);
    assertThat(as(() -> balances.get(dst, false)).balance())
        .isEqualTo(BigInteger.valueOf(100L * parents.size()));
    // Nothing is driven twice: a second pass of both jobs adds no copy.
    recoveryJob.tick();
    sweeperJob.tick();
    Thread.sleep(1500);
    awaitExactlyOneAppliedCopyEach(parents);
  }

  // test-parity (ticket 18, pending until 17): flush Redis, the scheduled transaction still
  // applies, from the sweeper once it is overdue by more than scheduled-grace.
  @Test
  void aScheduledTransactionStillAppliesAfterRedisIsFlushed() {
    stopConsumers();
    String src = balance();
    String dst = balance();
    Instant scheduledFor =
        clock.instant().plus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.SECONDS);
    Transaction parent = as(() -> transactions.record(transfer("1", src, dst, scheduledFor)));
    awaitAllPublished(1);

    redisson.getKeys().flushall();
    startConsumers();
    clock.set(scheduledFor.plus(Duration.ofMinutes(1)));
    assertThat(sweeperJob.tick()).isTrue();
    assertThat(children(parent.transactionId())).isEmpty(); // within the grace: not yet

    clock.set(scheduledFor.plus(Duration.ofMinutes(3)));
    assertThat(sweeperJob.tick()).isTrue();
    awaitExactlyOneAppliedCopyEach(List.of(parent));
  }

  // Ticket 21's timers are swept too: a hold whose auto-void timer Redis lost is voided once it is
  // overdue by more than scheduled-grace.
  @Test
  void anInflightExpiryTimerLostWithRedisStillVoidsTheHold() {
    String src = balance();
    String dst = balance();
    Instant expiry = clock.instant().plus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.SECONDS);
    NewTransaction hold =
        new NewTransaction(
            new BigDecimal("1"),
            null,
            100,
            "ref_" + UUID.randomUUID(),
            "hold",
            "USD",
            src,
            dst,
            true,
            BigDecimal.ZERO,
            true,
            false,
            true,
            null,
            null,
            expiry,
            null,
            Map.of());
    Transaction held = as(() -> transactions.record(hold));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            redisson
                    .getScoredSortedSet(RedisInflightTimerScheduler.ZSET, StringCodec.INSTANCE)
                    .size()
                > 0);

    redisson.getKeys().flushall();
    clock.set(expiry.plus(Duration.ofMinutes(3)));
    assertThat(sweeperJob.tick()).isTrue();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(children(held.transactionId()))
                .contains(held.transactionId() + "_void_timer:VOID"));
  }

  private void awaitAllPublished(int tasks) {
    await().atMost(Duration.ofSeconds(20)).until(() -> waitingTasks() >= tasks);
  }

  private long waitingTasks() {
    long total = redisson.getScoredSortedSet(DelayedQueue.KEY, StringCodec.INSTANCE).size();
    for (int p = 1; p <= 4; p++) {
      total += redisson.getStream("ledger:q:txn:" + p, StringCodec.INSTANCE).size();
    }
    return total;
  }

  private void flushAndRestartRedis() {
    redisson.getKeys().flushall();
    REDIS.getDockerClient().restartContainerCmd(REDIS.getContainerId()).withTimeout(5).exec();
    await()
        .atMost(Duration.ofSeconds(30))
        .ignoreExceptions()
        .until(() -> {
          redisson.getBucket("ledger:probe", StringCodec.INSTANCE).set("ok");
          return true;
        });
    assertThat(waitingTasks()).isZero();
  }

  private void stopConsumers() {
    worker.stop();
    movers.forEach(DelayedMover::stop);
  }

  private void startConsumers() {
    movers.forEach(DelayedMover::start);
    worker.start();
  }

  private void awaitExactlyOneAppliedCopyEach(List<Transaction> parents) {
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> {
          for (Transaction parent : parents) {
            assertThat(children(parent.transactionId()))
                .as(parent.reference())
                .containsExactly(parent.reference() + "_q:APPLIED");
          }
        });
  }

  private List<String> children(String parentId) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT reference, status FROM ledger.transactions WHERE parent_transaction = ?")) {
      ps.setString(1, parentId);
      List<String> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1) + ":" + rs.getString(2));
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static NewTransaction transfer(
      String amount, String src, String dst, @Nullable Instant scheduledFor) {
    return new NewTransaction(
        new BigDecimal(amount),
        null,
        100,
        "ref_" + UUID.randomUUID(),
        "restart",
        "USD",
        src,
        dst,
        true,
        BigDecimal.ZERO,
        false,
        false,
        false,
        null,
        scheduledFor,
        null,
        null,
        Map.of());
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
