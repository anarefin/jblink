package com.jblink.ledger.queue.hotlane;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.producer.QueueLaneRouter;
import com.jblink.ledger.service.QueuedPairService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Picks the lane of a queued task as it is enqueued (04 §3.6; Jblink {@code ResolveQueueLane}): a
 * HOT pair's tasks go to the hot lane, every other one to its partition. A pair changes lane only
 * once nothing else of it is still pending, so its transactions are never reordered:
 *
 * <ul>
 *   <li>PROMOTING: to the hot lane, and HOT, once the pair's other queued transactions are done;
 *       until then to the partition;
 *   <li>HOT: to the hot lane while contention is recent; when it stopped, COOLING_DOWN if some are
 *       still pending (to the hot lane), else back to NORMAL (to the partition);
 *   <li>COOLING_DOWN: to the hot lane until the pair's backlog is done, then NORMAL.
 * </ul>
 *
 * Fails open: a Redis or database error routes to the partition (as Jblink does).
 */
public class HotPairRouter implements QueueLaneRouter {

  public static final String ROUTED_METRIC = "ledger.hotpairs.lane.routed.total";

  private static final Logger log = LoggerFactory.getLogger(HotPairRouter.class);

  private final HotPairs pairs;
  private final QueuedPairService backlog;
  private final HotLaneProperties properties;
  private final MeterRegistry meters;

  public HotPairRouter(
      HotPairs pairs,
      QueuedPairService backlog,
      HotLaneProperties properties,
      MeterRegistry meters) {
    this.pairs = pairs;
    this.backlog = backlog;
    this.properties = properties;
    this.meters = meters;
  }

  @Override
  public String route(
      TransactionTask task,
      String partitionStream,
      String source,
      @Nullable String destination,
      @Nullable String currency) {
    if (destination == null || currency == null) {
      return partitionStream;
    }
    boolean hot;
    try {
      hot =
          TenantContext.callAs(
              task.tenantId(),
              () ->
                  hot(
                      task,
                      new QueuedPairService.Pair(source, destination, currency),
                      HotPairs.pairKey(source, destination, currency)));
    } catch (RuntimeException e) {
      log.warn(
          "hot-pair lane lookup failed, using the partition: {}", e.getClass().getSimpleName());
      return partitionStream;
    }
    if (!hot) {
      return partitionStream;
    }
    LedgerMetrics.counter(meters, ROUTED_METRIC, "lane", "hot").increment();
    return properties.queueName();
  }

  private boolean hot(TransactionTask task, QueuedPairService.Pair pair, String pairKey) {
    String tenant = task.tenantId();
    return switch (pairs.state(tenant, pairKey)) {
      case NORMAL -> false;
      case PROMOTING -> {
        if (pending(task, pair) > 0) {
          yield false;
        }
        pairs.activateHot(tenant, pairKey);
        log.info("hot pair promoted to the hot lane (tenant {})", tenant);
        yield true;
      }
      case HOT -> {
        if (pairs.hasRecentContention(tenant, pairKey)) {
          yield true;
        }
        if (pending(task, pair) > 0) {
          pairs.startCoolingDown(tenant, pairKey);
          yield true;
        }
        pairs.setNormal(tenant, pairKey);
        log.info("hot pair demoted to its partition (tenant {})", tenant);
        yield false;
      }
      case COOLING_DOWN -> {
        if (pending(task, pair) > 0) {
          yield true;
        }
        pairs.setNormal(tenant, pairKey);
        log.info("hot pair cooled down to its partition (tenant {})", tenant);
        yield false;
      }
    };
  }

  private long pending(TransactionTask task, QueuedPairService.Pair pair) {
    return backlog.pendingOnPair(pair, task.parentTransactionId());
  }
}
