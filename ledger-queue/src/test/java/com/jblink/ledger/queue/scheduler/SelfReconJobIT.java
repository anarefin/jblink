package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.queue.support.OwnDatabase;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.model.LedgerEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Jledger 12 (D-112.1): the self-reconciliation job on the worker profile. The cron is read in the
 * business timezone, and of several workers ticking over the same fire exactly one runs it
 * (ShedLock lock per fire). The class has a database of its own: the last fire is ledger-wide.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true",
      "ledger.self-recon.tick=2m"
    })
@Import(SelfReconJobIT.Database.class)
@DirtiesContext
class SelfReconJobIT {

  static final String DATABASE = "self_recon_job_it";
  static final BusinessTimezone DHAKA = BusinessTimezone.of("Asia/Dhaka");

  @TestConfiguration(proxyBeanMethods = false)
  static class Database {
    @Bean
    static DynamicPropertyRegistrar ownDatabase() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @Autowired SelfReconJob job;
  @Autowired LockProvider lockProvider;
  @Autowired SelfReconciliationService selfRecon;
  @Autowired LedgerEventService feed;
  @Autowired Clock clock;
  @Autowired RedissonClient redisson;

  /** Forgets earlier runs: their locks, the last fire and the events (as the superuser). */
  @BeforeEach
  void noRunYet() throws SQLException {
    redisson.getKeys().deleteByPattern("ledger:lock:shedlock:" + SelfReconJob.LOCK_PREFIX + "*");
    try (Connection c = OwnDatabase.superuser(DATABASE);
        Statement st = c.createStatement()) {
      st.execute("SET session_replication_role = replica");
      st.execute("DELETE FROM ledger.self_recon_last_fire");
      st.execute("DELETE FROM ledger.ledger_events");
      st.execute("DELETE FROM ledger.ledger_event_keys");
      st.execute("DELETE FROM ledger.ledger_event_inbox"); // events not yet sequenced (ADR 0006)
    }
  }

  @Test
  void theJobBeanUsesTheDefaultDailyCron() {
    assertThat(job.cron()).isEqualTo(SelfReconSchedule.DEFAULT_CRON);
  }

  // 00:30 Asia/Dhaka (UTC+6) on 11 Dec is 18:30Z on 10 Dec; 00:30Z is no fire in Dhaka.
  @Test
  void theDailyCronFiresInTheBusinessTimezone() {
    Instant utcHalfPast = Instant.parse("2026-12-10T00:30:00Z");
    assertThat(
            node(SelfReconSchedule.DEFAULT_CRON, DHAKA, utcHalfPast.minusSeconds(10))
                .tick(utcHalfPast.plusSeconds(5)))
        .isFalse();
    assertThat(completed()).isEmpty();

    Instant fire = Instant.parse("2026-12-10T18:30:00Z");
    SelfReconJob node = node(SelfReconSchedule.DEFAULT_CRON, DHAKA, fire.minusSeconds(10));

    assertThat(node.tick(fire.plusSeconds(5))).isTrue();
    assertThat(completed())
        .singleElement()
        .satisfies(e -> assertThat(e.payload()).containsEntry("scheduled_for", fire.toString()));
  }

  // Four workers tick over the same every-minute fire: exactly one runs it.
  @Test
  void ofWorkersTickingTogetherOneRunsEachFire() throws Exception {
    Instant fire = Instant.parse("2026-12-10T10:01:00Z");
    List<SelfReconJob> nodes = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      nodes.add(node("0 * * * * *", BusinessTimezone.UTC, fire.minusSeconds(20)));
    }
    List<Future<Boolean>> runs = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (SelfReconJob node : nodes) {
        runs.add(pool.submit(() -> node.tick(fire.plusSeconds(2))));
      }
    }
    int ran = 0;
    for (Future<Boolean> run : runs) {
      if (run.get()) {
        ran++;
      }
    }
    assertThat(ran).isOne();
    assertThat(completed()).hasSize(1);

    // The next fire runs again.
    Instant next = fire.plusSeconds(60);
    assertThat(nodes.getFirst().tick(next.plusSeconds(1))).isTrue();
    assertThat(completed()).hasSize(2);
  }

  // A fire while every worker was down runs once when a worker starts again: the window starts at
  // the last scheduled run, stored with the run, not at the worker's start-up.
  @Test
  void aFireMissedAcrossARestartRunsOnce() {
    Instant first = Instant.parse("2026-12-10T18:30:00Z"); // 00:30 Dhaka on 11 Dec
    assertThat(
            node(SelfReconSchedule.DEFAULT_CRON, DHAKA, first.minusSeconds(10))
                .tick(first.plusSeconds(5)))
        .isTrue();

    // Every worker is down over the next fire (00:30 Dhaka on 12 Dec); one starts 10 minutes later.
    Instant missed = first.plus(Duration.ofDays(1));
    Instant boot = missed.plusSeconds(600);
    SelfReconJob restarted = node(SelfReconSchedule.DEFAULT_CRON, DHAKA, boot);

    assertThat(restarted.tick(boot.plusSeconds(15))).isTrue();
    assertThat(completed())
        .extracting(e -> e.payload().get("scheduled_for"))
        .containsExactly(first.toString(), missed.toString());
    assertThat(restarted.tick(boot.plusSeconds(30))).isFalse();
    assertThat(completed()).hasSize(2);
  }

  @Test
  void aTickWithNoFireInItsWindowRunsNothing() {
    Instant start = Instant.parse("2026-12-10T10:00:05Z");
    SelfReconJob node = node(SelfReconSchedule.DEFAULT_CRON, DHAKA, start);

    assertThat(node.tick(start.plusSeconds(30))).isFalse();
    assertThat(completed()).isEmpty();
  }

  private SelfReconJob node(String cron, BusinessTimezone zone, Instant lastTick) {
    return new SelfReconJob(
        new DefaultLockingTaskExecutor(lockProvider),
        selfRecon,
        zone,
        cron,
        Duration.ofMinutes(30),
        Duration.ofMinutes(5),
        clock,
        lastTick);
  }

  private List<LedgerEvent> completed() {
    return feed.feed(0, LedgerEventService.MAX_LIMIT, LedgerEventNames.SELF_RECON_COMPLETED)
        .events();
  }
}
