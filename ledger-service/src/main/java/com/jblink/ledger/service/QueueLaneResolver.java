package com.jblink.ledger.service;

import com.jblink.ledger.service.domain.QueueLane;

/**
 * Chooses the lane of a new queued transaction at accept, before its parent row is inserted
 * (hot-accounts spec §3, §8), so the row never counts itself as pending. Implemented by the queue
 * module's hot-pair state machine while {@code ledger.queue.hot-lane.enabled=true}; otherwise
 * {@link #NORMAL_ONLY} is used.
 *
 * <p>An implementation never fails the accept: a Redis or database error gives {@link
 * QueueLane#NORMAL}.
 */
@FunctionalInterface
public interface QueueLaneResolver {

  /** The default without a hot lane: every transaction on the normal lane. */
  QueueLaneResolver NORMAL_ONLY =
      new QueueLaneResolver() {
        @Override
        public QueueLane resolve(String source, String destination, String currency) {
          return QueueLane.NORMAL;
        }

        @Override
        public boolean hotLaneEnabled() {
          return false;
        }
      };

  /** The lane of a new transaction of the pair (source, destination, currency). */
  QueueLane resolve(String source, String destination, String currency);

  /**
   * Whether the hot lane is on. While it is off, a lane saved earlier as {@code hot} is ignored, so
   * {@code enable-coalescing=false} switches batching off completely (D-6).
   */
  default boolean hotLaneEnabled() {
    return true;
  }
}
