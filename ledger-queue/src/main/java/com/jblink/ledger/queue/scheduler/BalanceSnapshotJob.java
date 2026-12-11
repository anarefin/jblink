package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.EodService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.schedule.EodSchedule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockingTaskExecutor.TaskResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The per-tenant end of day (03 §12, 02 §2.9; jledger 17, D-117.1): every worker ticks every {@code
 * ledger.snapshots.tick} under a ShedLock lock ({@value #LOCK_NAME}), so one node at a time walks
 * the tenants. For each tenant the cron {@code ledger.snapshots.cron} is read in the tenant's
 * timezone; when its latest fire has made a business date due that is not closed yet, {@link
 * EodService#close} takes the EOD snapshots and runs the integrity check. A closed business date is
 * never run again, so a second tick writes nothing.
 */
public class BalanceSnapshotJob {

  public static final String LOCK_NAME = "balance-snapshots";

  private static final int TENANT_PAGE = 100;
  private static final Logger log = LoggerFactory.getLogger(BalanceSnapshotJob.class);

  private final LockingTaskExecutor locks;
  private final TenantService tenants;
  private final EodService eod;
  private final EodSchedule schedule;
  private final int batchSize;
  private final Duration lockAtMostFor;
  private final Duration lockAtLeastFor;
  private final Clock clock;

  public BalanceSnapshotJob(
      LockingTaskExecutor locks,
      TenantService tenants,
      EodService eod,
      EodSchedule schedule,
      int batchSize,
      Duration lockAtMostFor,
      Duration lockAtLeastFor,
      Clock clock) {
    this.locks = locks;
    this.tenants = tenants;
    this.eod = eod;
    this.schedule = schedule;
    this.batchSize = batchSize;
    this.lockAtMostFor = lockAtMostFor;
    this.lockAtLeastFor = lockAtLeastFor;
    this.clock = clock;
  }

  /** The schedule's entry point; never throws, so the schedule survives failures. */
  @Scheduled(
      fixedDelayString = "${ledger.snapshots.tick:1m}",
      initialDelayString = "${ledger.snapshots.tick:1m}")
  public void scheduled() {
    try {
      run();
    } catch (RuntimeException e) {
      log.warn("balance snapshot job failed: {}", e.toString());
    }
  }

  /**
   * One run if this node wins the lock.
   *
   * @return the EOD snapshots written, or {@code -1} when another node holds the lock
   */
  public int run() {
    TaskResult<Integer> result;
    try {
      result =
          locks.executeWithLock(
              this::snapshotAllTenants,
              // ShedLock's own clock: the lock lives in real time even when the EOD clock does not.
              new LockConfiguration(ClockProvider.now(), LOCK_NAME, lockAtMostFor, lockAtLeastFor));
    } catch (RuntimeException | Error e) {
      throw e;
    } catch (Throwable e) {
      throw new IllegalStateException(e);
    }
    if (!result.wasExecuted()) {
      log.debug("balance snapshot job skipped: another node holds {}", LOCK_NAME);
      return -1;
    }
    Integer written = result.getResult();
    return written == null ? 0 : written;
  }

  private Integer snapshotAllTenants() {
    int written = 0;
    Instant now = clock.instant();
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant tenant : page) {
        try {
          Optional<LocalDate> due =
              schedule.due(ZoneId.of(tenant.timezone()), now, tenant.createdAt());
          if (due.isPresent()) {
            EodService.Outcome outcome =
                TenantContext.callAs(tenant.tenantId(), () -> eod.close(due.get(), batchSize));
            written += outcome.written();
          }
        } catch (RuntimeException e) {
          log.warn("EOD of tenant {} failed: {}", tenant.tenantId(), e.toString());
        }
      }
      if (page.size() < TENANT_PAGE) {
        break;
      }
    }
    if (written > 0) {
      log.info("EOD job wrote {} snapshots", written);
    }
    return written;
  }
}
