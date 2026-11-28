package com.jblink.ledger.service;

/**
 * The queue-wide admission check made before a queued transaction is persisted (04 §7, 03 §3 step
 * 6), implemented by the queue module from Redis {@code INFO memory} and the queue depths. Absent
 * when no queue module is on the classpath.
 */
public interface QueueBackpressure {

  /** {@code ledger.queue.backpressure.rejected.total{queue,reason}} (09 §2). */
  String REJECTED_METRIC = "ledger.queue.backpressure.rejected.total";

  /** The {@code queue} tag of a refusal: the transaction partition streams. */
  String QUEUE_TAG = "ledger:q:txn";

  /** Jblink's {@code ErrQueueBackpressure} message. */
  String MESSAGE = "queue backpressure: redis memory or pending task limit reached";

  /**
   * Returns when a new queued transaction may be accepted. Fails open: an error of the check itself
   * lets the request through.
   *
   * @throws com.jblink.ledger.common.exception.ServiceUnavailableException {@code
   *     QUEUE_BACKPRESSURE} when Redis is near its memory limit or the queues are too deep
   */
  void assertEnqueueAllowed();
}
