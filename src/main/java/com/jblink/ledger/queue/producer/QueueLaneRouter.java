package com.jblink.ledger.queue.producer;

import com.jblink.ledger.service.domain.QueueLane;

/**
 * Which stream a due queued task is added to (04 §3.1, §3.6; hot-accounts spec §3 "Choosing the
 * queue"): the hot-pair lane when the hot lane is enabled and the task's saved lane is {@code hot},
 * else its partition. The lane was chosen at accept and is never decided again here.
 */
@FunctionalInterface
public interface QueueLaneRouter {

  /** The hot lane is disabled: every task to its partition, whatever lane it was saved with. */
  QueueLaneRouter PARTITIONS = (partitionStream, lane) -> partitionStream;

  /**
   * The stream for a task saved with {@code lane}.
   *
   * @param partitionStream the source's partition stream
   */
  String route(String partitionStream, QueueLane lane);

  /**
   * Called once a task saved with {@code lane} is on the stream {@link #route} gave, so a router
   * can count what was really routed.
   */
  default void onRouted(QueueLane lane) {}
}
