package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.service.SelfReconciliationService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockingTaskExecutor.TaskResult;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The daily self-reconciliation (jledger 12, Q16, D-112.1). Every {@code ledger.self-recon.tick}
 * each worker looks at the window since its previous tick and asks whether {@code
 * ledger.self-recon.cron} fired in that window in the ledger's business timezone ({@link
 * BusinessTimezone}, {@link SelfReconSchedule}). For a due fire it takes the ShedLock lock {@value
 * #LOCK_PREFIX}{@code <fire epoch second>}; the worker that wins runs {@link
 * SelfReconciliationService}. The lock outlives the run by {@code lock-at-least-for}, longer than a
 * tick plus any clock skew, so the other workers seeing the same fire skip it: one run per fire.
 * The event's dedup key on the fire is the last guard.
 *
 * <p>The window starts at the last scheduled run, stored with the run in a single row ({@link
 * SelfReconciliationService#lastScheduledFire}); with none yet it starts at the worker's start-up.
 * So a fire while every worker was down runs once (the latest missed one) when a worker starts
 * again. Before running, the stored fire is read again, so a fire another worker already ran is not
 * run twice once its lock has expired. {@code POST /admin/self-recon/run} runs one on demand.
 */
public class SelfReconJob {

  public static final String LOCK_PREFIX = "self-recon:";

  private static final Logger log = LoggerFactory.getLogger(SelfReconJob.class);

  private final LockingTaskExecutor locks;
  private final SelfReconciliationService selfRecon;
  private final BusinessTimezone timezone;
  private final String cron;
  private final SelfReconSchedule schedule;
  private final Duration lockAtMostFor;
  private final Duration lockAtLeastFor;
  private final Clock clock;
  private Instant lastTick;

  /** When this worker started: the window start while no scheduled run is stored. */
  private final Instant started;

  /** Where the next window starts: the last fire run or seen (cached); null until first read. */
  private @Nullable Instant windowStart;

  /**
   * A job whose first window starts at {@code lastTick}.
   *
   * @throws IllegalArgumentException when {@code cron} is not a valid six-field cron expression
   */
  public SelfReconJob(
      LockingTaskExecutor locks,
      SelfReconciliationService selfRecon,
      BusinessTimezone timezone,
      String cron,
      Duration lockAtMostFor,
      Duration lockAtLeastFor,
      Clock clock,
      Instant lastTick) {
    this.locks = locks;
    this.selfRecon = selfRecon;
    this.timezone = timezone;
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
   * One tick: runs the reconciliation if the schedule fired in {@code (previous tick, now]} and
   * this worker wins the fire's lock.
   *
   * @return whether this worker ran a reconciliation
   */
  public synchronized boolean tick(Instant now) {
    Instant previous = lastTick;
    lastTick = now;
    if (!now.isAfter(previous)) {
      return false;
    }
    try {
      Instant after = windowStart;
      if (after == null) {
        after = selfRecon.lastScheduledFire().orElse(started);
        windowStart = after;
      }
      Optional<Instant> fire = schedule.dueFire(timezone.zone(), after, now);
      if (fire.isEmpty()) {
        return false;
      }
      // Another worker may have run it already: the stored last fire says so.
      Optional<Instant> stored = selfRecon.lastScheduledFire();
      if (stored.isPresent() && !stored.get().isBefore(fire.get())) {
        windowStart = stored.get();
        return false;
      }
      windowStart = fire.get();
      return runLocked(fire.get());
    } catch (RuntimeException e) {
      log.warn("self-reconciliation failed: {}", e.toString());
      return false;
    }
  }

  private boolean runLocked(Instant fire) {
    String name = LOCK_PREFIX + fire.getEpochSecond();
    try {
      TaskResult<Object> result =
          locks.executeWithLock(
              () -> selfRecon.run(fire),
              new LockConfiguration(clock.instant(), name, lockAtMostFor, lockAtLeastFor));
      return result.wasExecuted();
    } catch (Error e) {
      throw e;
    } catch (Throwable e) {
      log.warn("self-reconciliation failed: {}", e.toString());
      return false;
    }
  }
}
