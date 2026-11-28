package com.jblink.ledger.queue.producer;

import com.jblink.ledger.service.model.TransactionTask;
import org.jspecify.annotations.Nullable;

/**
 * Which stream a due queued task is added to (04 §3.1, §3.6): its partition, or the hot-pair lane
 * of ticket 19. Without the lane every task goes to its partition.
 */
@FunctionalInterface
public interface QueueLaneRouter {

  /** Every task to its partition. */
  QueueLaneRouter PARTITIONS =
      (task, partitionStream, source, destination, currency) -> partitionStream;

  /**
   * The stream for {@code task}.
   *
   * @param partitionStream the source's partition stream
   * @param destination the destination balance, when the event carries it
   * @param currency the currency, when the event carries it
   */
  String route(
      TransactionTask task,
      String partitionStream,
      String source,
      @Nullable String destination,
      @Nullable String currency);
}
