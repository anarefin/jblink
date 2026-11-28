package com.jblink.ledger.queue.scheduler;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Delayed work recorded in Postgres that the sweeper re-enqueues when it is overdue (04 §5). The
 * scheduled transactions are one source ({@link ScheduledTransactionSweepSource}); ticket 21
 * registers the inflight auto-commit and auto-expiry dates as another.
 */
public interface SweepSource {

  /**
   * One overdue item to enqueue again.
   *
   * @param id identifies the item for the re-enqueue cooldown (a transaction id, or {@code
   *     <txnId>:expiry})
   * @param stream the stream it is added to
   * @param fields the stream entry
   */
  record Item(String id, String stream, Map<String, String> fields) {}

  /** A bounded name, the metric tag of this source. */
  String name();

  /**
   * The bound tenant's overdue items at {@code now}.
   *
   * @param tenantId the bound tenant, for the entries it writes
   */
  List<Item> overdue(String tenantId, Instant now);
}
