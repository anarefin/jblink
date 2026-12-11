package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.service.EodService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.schedule.EodSchedule;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.function.Supplier;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockingTaskExecutor.TaskResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The end of day (03 §12, 02 §2.9; jledger 17, D-117.1): every worker ticks every {@code
 * ledger.snapshots.tick} under a ShedLock lock ({@value #LOCK_NAME}), so one node at a time closes
 * the day. The cron {@code ledger.snapshots.cron} is read in the ledger's business timezone ({@link
 * BusinessTimezone}); every business date after the last closed one, up to the one the latest fire
 * has made due, is closed oldest first ({@link EodSchedule#dueDates}): {@link EodService#close}
 * takes the EOD snapshots and runs the integrity check. Keyed by business date, not by fire, an
 * outage of several days or a fire that daylight saving skipped loses no date. With no date closed
 * yet, the first is the one the first fire after the ledger opened closes. At most {@code
 * ledger.snapshots.max-catch-up-days} are caught up, and an older gap is logged and counted. A
 * closed business date is never run again, so a second tick writes nothing.
 */
public class BalanceSnapshotJob {

  public static final String LOCK_NAME = "balance-snapshots";

  /**
   * Counter: business dates left unclosed because the catch-up gap exceeded {@code
   * ledger.snapshots.max-catch-up-days} (no PII).
   */
  public static final String SKIPPED_METRIC = LedgerMetrics.EOD_SKIPPED_DATES;

  /** The default {@code ledger.snapshots.max-catch-up-days}. */
  public static final int DEFAULT_MAX_CATCH_UP_DAYS = 31;

  private static final Logger log = LoggerFactory.getLogger(BalanceSnapshotJob.class);

  private final LockingTaskExecutor locks;
  private final EodService eod;
  private final BusinessTimezone timezone;
  private final Supplier<Instant> openedAt;
  private final EodSchedule schedule;
  private final int batchSize;
  private final Duration lockAtMostFor;
  private final Duration lockAtLeastFor;
  private final Clock clock;
  private final int maxCatchUpDays;
  private final MeterRegistry meters;

  public BalanceSnapshotJob(
      LockingTaskExecutor locks,
      EodService eod,
      BusinessTimezone timezone,
      Supplier<Instant> openedAt,
      EodSchedule schedule,
      int batchSize,
      Duration lockAtMostFor,
      Duration lockAtLeastFor,
      Clock clock) {
    this(
        locks,
        eod,
        timezone,
        openedAt,
        schedule,
        batchSize,
        lockAtMostFor,
        lockAtLeastFor,
        clock,
        DEFAULT_MAX_CATCH_UP_DAYS,
        Metrics.globalRegistry);
  }

  /**
   * @param openedAt when the ledger opened (its general ledger was created): no business date
   *     before the first fire after it is closed
   * @param maxCatchUpDays the most business dates caught up after an outage; older unclosed dates
   *     are logged (WARN) and counted in {@value #SKIPPED_METRIC}
   */
  public BalanceSnapshotJob(
      LockingTaskExecutor locks,
      EodService eod,
      BusinessTimezone timezone,
      Supplier<Instant> openedAt,
      EodSchedule schedule,
      int batchSize,
      Duration lockAtMostFor,
      Duration lockAtLeastFor,
      Clock clock,
      int maxCatchUpDays,
      MeterRegistry meters) {
    this.locks = locks;
    this.eod = eod;
    this.timezone = timezone;
    this.openedAt = openedAt;
    this.schedule = schedule;
    this.batchSize = batchSize;
    this.lockAtMostFor = lockAtMostFor;
    this.lockAtLeastFor = lockAtLeastFor;
    this.clock = clock;
    this.maxCatchUpDays = maxCatchUpDays;
    this.meters = meters;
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
              this::snapshot,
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

  private Integer snapshot() {
    int written = 0;
    try {
      written = closeDue(clock.instant());
    } catch (RuntimeException e) {
      log.warn("EOD failed: {}", e.toString());
    }
    if (written > 0) {
      log.info("EOD job wrote {} snapshots", written);
    }
    return written;
  }

  /**
   * Closes, oldest first, every business date due since the last closed one. A failure stops the
   * catch-up there, so dates always close in order.
   */
  private int closeDue(Instant now) {
    EodSchedule.Due due =
        schedule.dueDates(
            timezone.zone(), now, openedAt.get(), eod.lastClosed().orElse(null), maxCatchUpDays);
    if (due.skipped() > 0) {
      log.warn(
          "EOD catch-up gap of {} business dates beyond the {}-day limit, not closed;"
              + " closing from {}",
          due.skipped(),
          maxCatchUpDays,
          due.dates().getFirst());
      meters.counter(SKIPPED_METRIC).increment((double) due.skipped());
    }
    int written = 0;
    for (LocalDate date : due.dates()) {
      written += eod.close(date, batchSize).written();
    }
    return written;
  }
}
