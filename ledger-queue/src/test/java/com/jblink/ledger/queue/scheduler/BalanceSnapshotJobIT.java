package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The daily snapshot job (03 §12, 09 §5) on the worker profile: {@code @Scheduled} by cron and
 * ShedLock-guarded in Redis, so of several nodes ticking together one snapshots every tenant, and a
 * second run the same UTC day writes nothing and fails nothing.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true",
      "ledger.snapshots.cron=0 0 0 1 1 *",
      "ledger.snapshots.batch-size=2"
    })
@Import(LedgerContainersConfiguration.class)
@DirtiesContext
class BalanceSnapshotJobIT {

  @Autowired BalanceSnapshotJob job;
  @Autowired LockProvider lockProvider;
  @Autowired List<ScheduledTaskHolder> scheduled;
  @Autowired BalanceSnapshotService snapshots;
  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired RedissonClient redisson;
  @Autowired Clock clock;

  List<String> ids;

  @BeforeEach
  void balances() {
    redisson.getKeys().delete("ledger:lock:shedlock:" + BalanceSnapshotJob.LOCK_NAME);
    ids = new ArrayList<>();
    for (int t = 0; t < 2; t++) {
      String tenant = tenants.create(NewTenant.named("snapshot-job", null)).tenant().tenantId();
      TenantContext.callAs(
          tenant,
          () -> {
            String ledger = ledgers.create(new NewLedger("snap", Map.of())).ledgerId();
            for (int i = 0; i < 3; i++) {
              ids.add(
                  balances
                      .create(
                          new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of()))
                      .balanceId());
            }
            return null;
          });
    }
  }

  @Test
  void theJobIsScheduledByCronInUtc() {
    assertThat(scheduled)
        .flatExtracting(ScheduledTaskHolder::getScheduledTasks)
        .anySatisfy(task ->
            assertThat(task.getTask())
                .isInstanceOfSatisfying(
                    CronTask.class,
                    cron -> assertThat(cron.getExpression()).isEqualTo("0 0 0 1 1 *")));
  }

  // Several nodes tick at once: exactly one runs, and every tenant's balances get one snapshot.
  @Test
  void ofNodesTickingTogetherOneSnapshotsEveryTenant() throws Exception {
    List<BalanceSnapshotJob> nodes = new ArrayList<>();
    nodes.add(job);
    for (int i = 0; i < 3; i++) {
      nodes.add(node(Duration.ofMinutes(5)));
    }
    List<Future<Integer>> runs = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (BalanceSnapshotJob node : nodes) {
        runs.add(pool.submit(node::run));
      }
    }
    int ran = 0;
    for (Future<Integer> run : runs) {
      if (run.get() >= 0) {
        ran++;
        assertThat(run.get()).isGreaterThanOrEqualTo(ids.size());
      }
    }
    assertThat(ran).isOne();
    for (String id : ids) {
      assertThat(snapshotCount(id)).isOne();
    }
    assertThat(redisson.getKeys().countExists("ledger:lock:shedlock:balance-snapshots")).isOne();

    // Within lock-at-least-for nobody runs again.
    assertThat(job.run()).isEqualTo(-1);
  }

  // 02 §2.9: a second run on the same UTC day neither duplicates nor fails.
  @Test
  void aSecondRunTheSameDayWritesNothing() {
    BalanceSnapshotJob node = node(Duration.ZERO);
    assertThat(node.run()).isGreaterThanOrEqualTo(ids.size());
    assertThat(node.run()).isZero();
    for (String id : ids) {
      assertThat(snapshotCount(id)).isOne();
    }
  }

  private BalanceSnapshotJob node(Duration lockAtLeastFor) {
    return new BalanceSnapshotJob(
        new DefaultLockingTaskExecutor(lockProvider),
        tenants,
        snapshots,
        2,
        Duration.ofHours(1),
        lockAtLeastFor,
        clock);
  }

  private static int snapshotCount(String balanceId) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.balance_snapshots WHERE balance_id = ?")) {
      ps.setString(1, balanceId);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
