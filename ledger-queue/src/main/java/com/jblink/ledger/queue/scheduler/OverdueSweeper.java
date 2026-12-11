package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The sweeper (04 §5): delayed actions are also recorded in Postgres, so Redis loss never drops
 * one. Run leader-elected every {@code ledger.recovery.sweep-interval} (1m), it asks every {@link
 * SweepSource} for overdue items and adds each to its stream again.
 *
 * <p>An item it re-enqueued is marked {@code ledger:sweeper:<id>} for {@code reenqueue-cooldown},
 * so a backlog that is merely slow is not flooded with copies every minute; a Redis flush clears
 * the markers along with the lost entries. Re-enqueued items are counted in {@value #METRIC}{@code
 * {source}}.
 */
public class OverdueSweeper {

  public static final String METRIC = "ledger.recovery.sweeper.reenqueued.total";

  private static final Logger log = LoggerFactory.getLogger(OverdueSweeper.class);

  private final RedissonClient redisson;
  private final List<SweepSource> sources;
  private final Duration cooldown;
  private final Clock clock;
  private final MeterRegistry meters;

  public OverdueSweeper(
      RedissonClient redisson,
      List<SweepSource> sources,
      Duration cooldown,
      Clock clock,
      MeterRegistry meters) {
    this.redisson = redisson;
    this.sources = List.copyOf(sources);
    this.cooldown = cooldown;
    this.clock = clock;
    this.meters = meters;
  }

  /** The marker key of a re-enqueued item (ruling 9). */
  public static String markerKey(String itemId) {
    return RedisKeys.sweeperClaim(itemId);
  }

  /** One sweep; returns the items re-enqueued. */
  public int sweep() {
    try {
      return sweepSources();
    } catch (RuntimeException e) {
      log.warn("sweep failed: {}", e.toString());
      return 0;
    }
  }

  private int sweepSources() {
    Instant now = clock.instant();
    int enqueued = 0;
    for (SweepSource source : sources) {
      for (SweepSource.Item item : source.overdue(now)) {
        RBucket<String> marker = redisson.getBucket(markerKey(item.id()), StringCodec.INSTANCE);
        if (!marker.setIfAbsent(now.toString(), cooldown)) {
          continue;
        }
        try {
          item.enqueue().run();
        } catch (RuntimeException e) {
          marker.delete();
          throw e;
        }
        LedgerMetrics.counter(meters, METRIC, "source", source.name()).increment();
        log.info("sweeper re-enqueued overdue {} {}", source.name(), item.id());
        enqueued++;
      }
    }
    return enqueued;
  }
}
