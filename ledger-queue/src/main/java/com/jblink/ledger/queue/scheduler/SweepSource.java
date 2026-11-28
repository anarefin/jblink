package com.jblink.ledger.queue.scheduler;

import java.time.Instant;
import java.util.List;

/**
 * Delayed work recorded in Postgres that the sweeper re-enqueues when it is overdue (04 §5). The
 * scheduled transactions are one source ({@link ScheduledTransactionSweepSource}), the inflight
 * auto-commit and auto-expiry dates of ticket 21 another ({@link InflightTimerSweepSource}).
 */
public interface SweepSource {

  /**
   * One overdue item to enqueue again.
   *
   * @param id identifies the item for the re-enqueue cooldown (a transaction id, or an inflight
   *     timer's task id such as {@code <txnId>:expiry})
   * @param enqueue puts it back on its queue
   */
  record Item(String id, Runnable enqueue) {}

  /** A bounded name, the metric tag of this source. */
  String name();

  /**
   * The bound tenant's overdue items at {@code now}.
   *
   * @param tenantId the bound tenant, for the entries it writes
   */
  List<Item> overdue(String tenantId, Instant now);
}
