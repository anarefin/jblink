package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.model.LedgerEvent;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Jledger 12 (D-112.1): the self-reconciliation job on the worker profile. The cron is read in each
 * tenant's timezone, and of several workers ticking over the same fire exactly one runs each tenant
 * (ShedLock lock per tenant and fire).
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true",
      "ledger.self-recon.tick=2m"
    })
@Import(LedgerContainersConfiguration.class)
@DirtiesContext
class SelfReconJobIT {

  @Autowired SelfReconJob job;
  @Autowired LockProvider lockProvider;
  @Autowired TenantService tenants;
  @Autowired SelfReconciliationService selfRecon;
  @Autowired LedgerEventService feed;
  @Autowired Clock clock;

  String dhaka;
  String utc;

  @BeforeEach
  void tenants() {
    dhaka =
        tenants
            .create(new NewTenant("recon-dhaka", null, Map.of(), "Asia/Dhaka"))
            .tenant()
            .tenantId();
    utc = tenants.create(new NewTenant("recon-utc", null, Map.of(), "UTC")).tenant().tenantId();
  }

  @Test
  void theJobBeanUsesTheDefaultDailyCron() {
    assertThat(job.cron()).isEqualTo(SelfReconSchedule.DEFAULT_CRON);
  }

  // 00:30 Asia/Dhaka (UTC+6) on 11 Dec is 18:30Z on 10 Dec: only the Dhaka tenant is due.
  @Test
  void theDailyCronFiresInEachTenantsTimezone() {
    Instant fire = Instant.parse("2026-12-10T18:30:00Z");
    SelfReconJob node = node(SelfReconSchedule.DEFAULT_CRON, fire.minusSeconds(10));

    List<String> ran = node.tick(fire.plusSeconds(5));

    assertThat(ran).contains(dhaka).doesNotContain(utc);
    assertThat(completed(dhaka))
        .singleElement()
        .satisfies(e -> assertThat(e.payload()).containsEntry("scheduled_for", fire.toString()));
    assertThat(completed(utc)).isEmpty();

    // 00:30 UTC the next day is due for the UTC tenant only.
    Instant utcFire = Instant.parse("2026-12-11T00:30:00Z");
    SelfReconJob later = node(SelfReconSchedule.DEFAULT_CRON, utcFire.minusSeconds(10));
    assertThat(later.tick(utcFire.plusSeconds(5))).contains(utc).doesNotContain(dhaka);
    assertThat(completed(utc)).hasSize(1);
    assertThat(completed(dhaka)).hasSize(1);
  }

  // Four workers tick over the same every-minute fire: each tenant runs exactly once.
  @Test
  void ofWorkersTickingTogetherOneRunsEachTenantPerFire() throws Exception {
    Instant fire = Instant.parse("2026-12-10T10:01:00Z");
    List<SelfReconJob> nodes = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      nodes.add(node("0 * * * * *", fire.minusSeconds(20)));
    }
    List<Future<List<String>>> runs = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (SelfReconJob node : nodes) {
        runs.add(pool.submit(() -> node.tick(fire.plusSeconds(2))));
      }
    }
    List<String> all = new ArrayList<>();
    for (Future<List<String>> run : runs) {
      all.addAll(run.get());
    }
    assertThat(all.stream().filter(dhaka::equals)).hasSize(1);
    assertThat(all.stream().filter(utc::equals)).hasSize(1);
    assertThat(completed(dhaka)).hasSize(1);
    assertThat(completed(utc)).hasSize(1);

    // The next fire runs again.
    Instant next = fire.plusSeconds(60);
    assertThat(nodes.getFirst().tick(next.plusSeconds(1))).contains(dhaka, utc);
    assertThat(completed(dhaka)).hasSize(2);
  }

  // A fire while every worker was down runs once when a worker starts again: each tenant's window
  // starts at its last scheduled run, stored with the run, not at the worker's start-up.
  @Test
  void aFireMissedAcrossARestartRunsOnce() {
    Instant first = Instant.parse("2026-12-10T18:30:00Z"); // 00:30 Dhaka on 11 Dec
    assertThat(
            node(SelfReconSchedule.DEFAULT_CRON, first.minusSeconds(10)).tick(first.plusSeconds(5)))
        .contains(dhaka);

    // Every worker is down over the next fire (00:30 Dhaka on 12 Dec); one starts 10 minutes later.
    Instant missed = first.plus(Duration.ofDays(1));
    Instant boot = missed.plusSeconds(600);
    SelfReconJob restarted = node(SelfReconSchedule.DEFAULT_CRON, boot);

    assertThat(restarted.tick(boot.plusSeconds(15))).contains(dhaka);
    assertThat(completed(dhaka))
        .extracting(e -> e.payload().get("scheduled_for"))
        .containsExactly(first.toString(), missed.toString());
    assertThat(restarted.tick(boot.plusSeconds(30))).doesNotContain(dhaka);
    assertThat(completed(dhaka)).hasSize(2);
  }

  @Test
  void aTickWithNoFireInItsWindowRunsNothing() {
    Instant start = Instant.parse("2026-12-10T10:00:05Z");
    SelfReconJob node = node(SelfReconSchedule.DEFAULT_CRON, start);

    assertThat(node.tick(start.plusSeconds(30))).isEmpty();
  }

  private SelfReconJob node(String cron, Instant lastTick) {
    return new SelfReconJob(
        new DefaultLockingTaskExecutor(lockProvider),
        tenants,
        selfRecon,
        cron,
        Duration.ofMinutes(30),
        Duration.ofMinutes(5),
        clock,
        lastTick);
  }

  private List<LedgerEvent> completed(String tenant) {
    return TenantContext.callAs(
            tenant,
            () -> feed.feed(0, LedgerEventService.MAX_LIMIT, LedgerEventNames.SELF_RECON_COMPLETED))
        .events();
  }
}
