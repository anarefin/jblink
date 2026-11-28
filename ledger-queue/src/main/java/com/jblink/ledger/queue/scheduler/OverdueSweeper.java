package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Tenant;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The sweeper (04 §5): delayed actions are also recorded in Postgres, so Redis loss never drops
 * one. Run leader-elected every {@code ledger.recovery.sweep-interval} (1m), it asks every {@link
 * SweepSource}, tenant by tenant, for overdue items and adds each to its stream again.
 *
 * <p>An item it re-enqueued is marked {@code ledger:{tenant}:sweeper:<id>} for {@code
 * reenqueue-cooldown}, so a backlog that is merely slow is not flooded with copies every minute; a
 * Redis flush clears the markers along with the lost entries. Re-enqueued items are counted in
 * {@value #METRIC}{@code {source}}.
 */
public class OverdueSweeper {

  public static final String METRIC = "ledger.recovery.sweeper.reenqueued.total";

  private static final int TENANT_PAGE = 100;
  private static final Logger log = LoggerFactory.getLogger(OverdueSweeper.class);

  private final RedissonClient redisson;
  private final TenantService tenants;
  private final List<SweepSource> sources;
  private final Duration cooldown;
  private final Clock clock;
  private final MeterRegistry meters;

  public OverdueSweeper(
      RedissonClient redisson,
      TenantService tenants,
      List<SweepSource> sources,
      Duration cooldown,
      Clock clock,
      MeterRegistry meters) {
    this.redisson = redisson;
    this.tenants = tenants;
    this.sources = List.copyOf(sources);
    this.cooldown = cooldown;
    this.clock = clock;
    this.meters = meters;
  }

  /** The marker key of a re-enqueued item (ruling 9: tenant-prefixed). */
  public static String markerKey(String tenantId, String itemId) {
    return "ledger:" + tenantId + ":sweeper:" + itemId;
  }

  /** One sweep of every tenant; returns the items re-enqueued. */
  public int sweep() {
    int total = 0;
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant tenant : page) {
        try {
          total += TenantContext.callAs(tenant.tenantId(), () -> sweep(tenant.tenantId()));
        } catch (RuntimeException e) {
          log.warn("sweep of tenant {} failed: {}", tenant.tenantId(), e.toString());
        }
      }
      if (page.size() < TENANT_PAGE) {
        break;
      }
    }
    return total;
  }

  private int sweep(String tenantId) {
    Instant now = clock.instant();
    int enqueued = 0;
    for (SweepSource source : sources) {
      for (SweepSource.Item item : source.overdue(tenantId, now)) {
        RBucket<String> marker =
            redisson.getBucket(markerKey(tenantId, item.id()), StringCodec.INSTANCE);
        if (!marker.setIfAbsent(now.toString(), cooldown)) {
          continue;
        }
        redisson
            .<String, String>getStream(item.stream(), StringCodec.INSTANCE)
            .add(StreamAddArgs.entries(item.fields()));
        LedgerMetrics.counter(meters, METRIC, "source", source.name()).increment();
        log.info(
            "sweeper re-enqueued overdue {} {} on {}", source.name(), item.id(), item.stream());
        enqueued++;
      }
    }
    return enqueued;
  }
}
