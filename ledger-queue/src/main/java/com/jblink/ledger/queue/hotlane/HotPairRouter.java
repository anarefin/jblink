package com.jblink.ledger.queue.hotlane;

import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.producer.QueueLaneRouter;
import com.jblink.ledger.service.QueueLaneResolver;
import com.jblink.ledger.service.QueuedPairService;
import com.jblink.ledger.service.domain.QueueLane;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The hot-pair lane while {@code ledger.queue.hot-lane.enabled=true} (04 §3.6; hot-accounts spec
 * §8).
 *
 * <p>At accept, before the parent row is inserted, {@link #resolve} chooses the lane of a new
 * queued transaction (Jblink {@code ResolveQueueLane}). A pair changes lane only once no committed
 * row of it is still pending on the lane it leaves. "Pending" counts the pair's unprocessed QUEUED
 * rows saved with the lane being checked:
 *
 * <ul>
 *   <li>NORMAL: normal lane;
 *   <li>PROMOTING: normal lane while normal jobs are pending; else HOT (activity set), hot lane;
 *   <li>HOT: hot lane while contention is recent; when it stopped, COOLING_DOWN (hot lane) if hot
 *       jobs are pending, else NORMAL (all keys deleted, normal lane);
 *   <li>COOLING_DOWN: hot lane while hot jobs are pending, then NORMAL (normal lane).
 * </ul>
 *
 * Fails open: a Redis or database error gives the normal lane and never rejects the transaction.
 *
 * <p><b>No order across lanes (ADR 0008).</b> Two concurrent requests of one pair may be saved on
 * different lanes, since a row that is not committed yet is not counted, and a hot pair runs beside
 * the other pairs of its source. Either can change which of two competing debits is refused, never
 * overspend: every posting still runs under the balance locks and the version check.
 *
 * <p>At dispatch, {@link #route} sends a task saved {@code hot} to the hot lane and any other to
 * its partition, without deciding again. Each task put on its stream counts {@code
 * ledger.hotpairs.lane.routed.total{lane}}, normal included; a request that is refused or rolled
 * back is never counted.
 */
public class HotPairRouter implements QueueLaneResolver, QueueLaneRouter {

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
  public QueueLane resolve(String source, String destination, String currency) {
    try {
      return lane(
          new QueuedPairService.Pair(source, destination, currency),
          HotPairs.pairKey(source, destination, currency));
    } catch (RuntimeException e) {
      log.warn(
          "hot-pair lane lookup failed, using the normal lane: {}", e.getClass().getSimpleName());
      return QueueLane.NORMAL;
    }
  }

  @Override
  public String route(String partitionStream, QueueLane lane) {
    return lane == QueueLane.HOT ? properties.queueName() : partitionStream;
  }

  @Override
  public void onRouted(QueueLane lane) {
    LedgerMetrics.counter(meters, ROUTED_METRIC, "lane", lane.stored()).increment();
  }

  private QueueLane lane(QueuedPairService.Pair pair, String pairKey) {
    return switch (pairs.state(pairKey)) {
      case NORMAL -> QueueLane.NORMAL;
      case PROMOTING -> {
        if (backlog.pendingOnPair(pair, QueueLane.NORMAL) > 0) {
          yield QueueLane.NORMAL;
        }
        pairs.activateHot(pairKey);
        log.info("hot pair promoted to the hot lane");
        yield QueueLane.HOT;
      }
      case HOT -> {
        if (pairs.hasRecentContention(pairKey)) {
          yield QueueLane.HOT;
        }
        if (backlog.pendingOnPair(pair, QueueLane.HOT) > 0) {
          pairs.startCoolingDown(pairKey);
          yield QueueLane.HOT;
        }
        pairs.setNormal(pairKey);
        log.info("hot pair demoted to its partition");
        yield QueueLane.NORMAL;
      }
      case COOLING_DOWN -> {
        if (backlog.pendingOnPair(pair, QueueLane.HOT) > 0) {
          yield QueueLane.HOT;
        }
        pairs.setNormal(pairKey);
        log.info("hot pair cooled down to its partition");
        yield QueueLane.NORMAL;
      }
    };
  }
}
