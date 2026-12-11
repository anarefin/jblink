package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Tenant;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockingTaskExecutor.TaskResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The daily self-reconciliation (jledger 12, Q16, D-112.1). Every {@code ledger.self-recon.tick}
 * each worker looks at the window since its previous tick and, for each tenant, asks whether {@code
 * ledger.self-recon.cron} fired in that window in the tenant's own timezone ({@link
 * SelfReconSchedule}). For a due fire it takes the ShedLock lock {@value #LOCK_PREFIX}{@code
 * <tenant>:<fire epoch second>}; the worker that wins runs {@link SelfReconciliationService} for
 * that tenant. The lock outlives the run by {@code lock-at-least-for}, longer than a tick plus any
 * clock skew, so the other workers seeing the same fire skip it: one run per tenant per fire. The
 * event's dedup key on the fire is the last guard.
 *
 * <p>Each tenant's window starts at its last scheduled run, stored with the run ({@link
 * SelfReconciliationService#lastScheduledFire}); a tenant that never had one starts at the worker's
 * start-up. So a fire while every worker was down runs once (the latest missed one) when a worker
 * starts again. Before running, the stored fire is read again, so a fire another worker already ran
 * is not run twice once its lock has expired. {@code POST /admin/self-recon/run} runs one on
 * demand.
 */
public class SelfReconJob {

  public static final String LOCK_PREFIX = "self-recon:";

  private static final Logger log = LoggerFactory.getLogger(SelfReconJob.class);

  private final LockingTaskExecutor locks;
  private final TenantService tenants;
  private final SelfReconciliationService selfRecon;
  private final String cron;
  private final SelfReconSchedule schedule;
  private final Duration lockAtMostFor;
  private final Duration lockAtLeastFor;
  private final Clock clock;
  private Instant lastTick;

  /** When this worker started: the window start of a tenant that never had a scheduled run. */
  private final Instant started;

  /** Per tenant, where the next window starts: its last fire run or seen (cached). */
  private final Map<String, Instant> windowStarts = new HashMap<>();

  /**
   * A job whose first window starts at {@code lastTick}.
   *
   * @throws IllegalArgumentException when {@code cron} is not a valid six-field cron expression
   */
  public SelfReconJob(
      LockingTaskExecutor locks,
      TenantService tenants,
      SelfReconciliationService selfRecon,
      String cron,
      Duration lockAtMostFor,
      Duration lockAtLeastFor,
      Clock clock,
      Instant lastTick) {
    this.locks = locks;
    this.tenants = tenants;
    this.selfRecon = selfRecon;
    this.cron = cron;
    this.schedule = SelfReconSchedule.of(cron);
    this.lockAtMostFor = lockAtMostFor;
    this.lockAtLeastFor = lockAtLeastFor;
    this.clock = clock;
    this.lastTick = lastTick;
    this.started = lastTick;
  }

  /** The cron expression, as configured. */
  public String cron() {
    return cron;
  }

  /** The schedule's entry point; never throws, so the schedule survives failures. */
  @Scheduled(
      fixedDelayString = "${ledger.self-recon.tick:15s}",
      initialDelayString = "${ledger.self-recon.tick:15s}")
  public void scheduled() {
    try {
      tick(clock.instant());
    } catch (RuntimeException e) {
      log.warn("self-reconciliation tick failed: {}", e.toString());
    }
  }

  /**
   * One tick: runs every tenant whose schedule fired in {@code (previous tick, now]} and whose lock
   * this worker wins.
   *
   * @return the tenants this worker reconciled
   */
  public synchronized List<String> tick(Instant now) {
    Instant previous = lastTick;
    lastTick = now;
    List<String> ran = new ArrayList<>();
    if (!now.isAfter(previous)) {
      return ran;
    }
    tenants.forEachTenant(tenant -> {
      String id = tenant.tenantId();
      try {
        Instant after = windowStarts.computeIfAbsent(id, t -> lastFire(t).orElse(started));
        Optional<Instant> fire = schedule.dueFire(zone(tenant), after, now);
        if (fire.isEmpty()) {
          return;
        }
        // Another worker may have run it already: the stored last fire says so.
        Optional<Instant> stored = lastFire(id);
        if (stored.isPresent() && !stored.get().isBefore(fire.get())) {
          windowStarts.put(id, stored.get());
          return;
        }
        windowStarts.put(id, fire.get());
        if (runLocked(id, fire.get())) {
          ran.add(id);
        }
      } catch (RuntimeException e) {
        log.warn("self-reconciliation of tenant {} failed: {}", id, e.toString());
      }
    });
    return ran;
  }

  private Optional<Instant> lastFire(String tenantId) {
    return TenantContext.callAs(tenantId, selfRecon::lastScheduledFire);
  }

  private boolean runLocked(String tenantId, Instant fire) {
    String name = LOCK_PREFIX + tenantId + ":" + fire.getEpochSecond();
    try {
      TaskResult<Object> result =
          locks.executeWithLock(
              () -> TenantContext.callAs(tenantId, () -> selfRecon.run(fire)),
              new LockConfiguration(clock.instant(), name, lockAtMostFor, lockAtLeastFor));
      return result.wasExecuted();
    } catch (Error e) {
      throw e;
    } catch (Throwable e) {
      log.warn("self-reconciliation of tenant {} failed: {}", tenantId, e.toString());
      return false;
    }
  }

  private static ZoneId zone(Tenant tenant) {
    try {
      return ZoneId.of(tenant.timezone());
    } catch (DateTimeException e) {
      return ZoneOffset.UTC;
    }
  }
}
