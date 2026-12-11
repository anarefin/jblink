package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.HotBalanceRebalanceConfiguration;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Jledger 15 (D-115.2): the shard rebalancer is a leader-elected job on worker instances. While
 * another instance holds {@code ledger:lock:job:shard-rebalancer} this one does nothing; of several
 * instances ticking together exactly one runs.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true",
      "ledger.hot-balances.rebalance.interval=1h"
    })
@Import(LedgerContainersConfiguration.class)
@DirtiesContext
class ShardRebalancerJobIT {

  static final String LOCK =
      LeaderElectedJob.LOCK_PREFIX + HotBalanceRebalanceConfiguration.JOB_NAME;

  @Autowired
  @Qualifier("shardRebalancerJob")
  LeaderElectedJob job;

  @Autowired RedissonClient redisson;
  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;

  String tenant;
  String hot;

  @BeforeEach
  void skewedHotBalance() {
    tenant = tenants.create(NewTenant.named("rebalancer-job", null)).tenant().tenantId();
    as(() -> {
      String ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
      hot =
          balances
              .create(new NewBalance(ledger, "USD", null, 100L, null, Map.of()).hot(8))
              .balanceId();
      // One credit lands on one shard: maximal skew.
      transactions.record(
          new NewTransaction(
              new BigDecimal("80.00"),
              null,
              100,
              "ref_" + UUID.randomUUID(),
              "fund",
              "USD",
              "@World",
              hot,
              true,
              BigDecimal.ZERO,
              false,
              false,
              true,
              null,
              null,
              null,
              null,
              Map.of()));
      return null;
    });
  }

  @Test
  void anInstanceThatDoesNotHoldTheLeaderLockDoesNotRebalance() throws Exception {
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try (ExecutorService leader = Executors.newSingleThreadExecutor()) {
      Future<?> other =
          leader.submit(() -> {
            RLock lock = redisson.getLock(LOCK);
            lock.lock();
            try {
              held.countDown();
              release.await();
            } finally {
              lock.unlock();
            }
            return null;
          });
      assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(job.tick()).isFalse();
      assertThat(rebalanceRows()).isZero();
      release.countDown();
      other.get();
    }

    assertThat(job.tick()).isTrue();
    assertThat(rebalanceRows()).isOne();
  }

  @Test
  void ofSeveralInstancesTickingTogetherExactlyOneRuns() throws Exception {
    int instances = 4;
    AtomicInteger runs = new AtomicInteger();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    List<LeaderElectedJob> nodes = new ArrayList<>();
    for (int i = 0; i < instances; i++) {
      nodes.add(
          new LeaderElectedJob(
              redisson,
              HotBalanceRebalanceConfiguration.JOB_NAME,
              Duration.ofHours(1),
              () -> {
                runs.incrementAndGet();
                started.countDown();
                try {
                  finish.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
              }));
    }
    try (ExecutorService pool = Executors.newFixedThreadPool(instances)) {
      List<Future<Boolean>> ticks = new ArrayList<>();
      ticks.add(pool.submit(nodes.getFirst()::tick));
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      for (LeaderElectedJob node : nodes.subList(1, instances)) {
        ticks.add(pool.submit(node::tick));
      }
      List<Boolean> results = new ArrayList<>();
      for (Future<Boolean> f : ticks.subList(1, instances)) {
        results.add(f.get());
      }
      finish.countDown();
      results.add(ticks.getFirst().get());
      assertThat(results).containsOnlyOnce(true);
    }
    assertThat(runs).hasValue(1);
  }

  private long rebalanceRows() {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.transactions WHERE tenant_id = ?"
                    + " AND source = ? AND destination = ?"
                    + " AND reference LIKE 'internal.rebalance.%'")) {
      ps.setString(1, tenant);
      ps.setString(2, hot);
      ps.setString(3, hot);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
