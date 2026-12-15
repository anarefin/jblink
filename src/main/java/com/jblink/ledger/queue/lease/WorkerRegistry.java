package com.jblink.ledger.queue.lease;

import java.time.Clock;
import java.time.Duration;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * The live worker instances (04 §4), so each can size its lease budget: a sorted set {@code
 * ledger:q:workers} of instance ids scored by their last heartbeat (epoch ms). An instance is live
 * while its heartbeat is younger than {@code heartbeatTtl}; older entries are pruned on read.
 */
public class WorkerRegistry {

  public static final String KEY = "ledger:q:workers";

  private final RScoredSortedSet<String> workers;
  private final String instanceId;
  private final Duration heartbeatTtl;
  private final Clock clock;

  public WorkerRegistry(
      RedissonClient redisson, String instanceId, Duration heartbeatTtl, Clock clock) {
    this.workers = redisson.getScoredSortedSet(KEY, StringCodec.INSTANCE);
    this.instanceId = instanceId;
    this.heartbeatTtl = heartbeatTtl;
    this.clock = clock;
  }

  /** Records that this instance is alive now. */
  public void heartbeat() {
    workers.add((double) clock.millis(), instanceId);
  }

  /** The number of live instances, this one included once it has a heartbeat. */
  public int live() {
    workers.removeRangeByScore(0, true, (double) (clock.millis() - heartbeatTtl.toMillis()), false);
    return workers.size();
  }

  /** Leaves the registry, so the others' budgets grow at their next rebalance. */
  public void deregister() {
    workers.remove(instanceId);
  }
}
