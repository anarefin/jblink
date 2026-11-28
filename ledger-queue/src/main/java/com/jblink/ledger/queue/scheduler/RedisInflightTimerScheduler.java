package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.service.InflightTimerScheduler;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.InflightTimer;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.redisson.api.RSetCache;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * {@link InflightTimerScheduler} on Redis (04 §5; ADR 0001; ticket 21). A timer is a member of its
 * own delay ZSET {@value #ZSET} (ticket 18's {@link DelayedQueue}, moved by the {@value #MOVER}
 * {@link DelayedMover}), scored by its due time and targeting {@link InflightTimer#STREAM}.
 *
 * <p>Dedup: the {@code RSetCache} {@value #SCHEDULED} holds {@code <tenant>:<taskId>} until the
 * timer is due, so a repeated schedule (an outbox redelivery) keeps the one pending timer. The ZSET
 * member is the timer's fields, which never change for one timer, so even past the cache a repeat
 * only rewrites the same member.
 *
 * <p>Recovery: Postgres is the record ({@code inflight_*_date}); {@link #reschedule} skips the
 * dedup so the sweeper (ticket 17) can put back a timer Redis lost, found with {@link
 * com.jblink.ledger.service.InflightTimerRecovery}. Both keys are global (ruling 9): every member
 * carries its {@code tenant_id}.
 */
public class RedisInflightTimerScheduler implements InflightTimerScheduler {

  /** The inflight timers' delay ZSET. */
  public static final String ZSET = "ledger:q:inflight-delayed";

  /** The metric tag and leader-lock suffix of {@link #ZSET}'s mover. */
  public static final String MOVER = "inflight-delayed";

  /** The task ids scheduled and not yet due. */
  public static final String SCHEDULED = "ledger:q:inflight-expiry:scheduled";

  public static final String SCHEDULED_METRIC = "ledger.inflight.timer.scheduled.total";

  /** The shortest dedup entry, for timers already due. */
  static final Duration MIN_HOLD = Duration.ofSeconds(1);

  private final DelayedQueue delayed;
  private final RSetCache<String> scheduled;
  private final String target;
  private final Clock clock;
  private final MeterRegistry meters;

  public RedisInflightTimerScheduler(
      RedissonClient redisson,
      DelayedQueue delayed,
      String scheduledKey,
      String target,
      Clock clock,
      MeterRegistry meters) {
    this.delayed = delayed;
    this.scheduled = redisson.getSetCache(scheduledKey, StringCodec.INSTANCE);
    this.target = target;
    this.clock = clock;
    this.meters = meters;
  }

  @Override
  public boolean schedule(InflightTimer timer) {
    Duration hold = timer.delay(clock);
    if (hold.compareTo(MIN_HOLD) < 0) {
      hold = MIN_HOLD;
    }
    if (!scheduled.addIfAbsent(hold, dedupKey(timer))) {
      count(timer, "duplicate");
      return false;
    }
    delayed.schedule(target, timer.toFields(), timer.dueAt());
    count(timer, "scheduled");
    return true;
  }

  @Override
  public void reschedule(InflightTimer timer) {
    delayed.schedule(target, timer.toFields(), timer.dueAt());
    count(timer, "rescheduled");
  }

  private void count(InflightTimer timer, String result) {
    LedgerMetrics.counter(
            meters, SCHEDULED_METRIC, "action", timer.action().wire(), "result", result)
        .increment();
  }

  static String dedupKey(InflightTimer timer) {
    return timer.tenantId() + ":" + timer.taskId();
  }
}
