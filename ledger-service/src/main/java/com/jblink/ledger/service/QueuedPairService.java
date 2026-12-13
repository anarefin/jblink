package com.jblink.ledger.service;

import com.jblink.ledger.service.domain.QueueLane;
import java.util.Optional;

/**
 * What the hot-pair lane (04 §3.6, ticket 19) reads from Postgres,: the (source, destination,
 * currency) pair of a queued transaction, and the pair's backlog.
 */
public interface QueuedPairService {

  /** A pair, with the currency as stored. */
  record Pair(String source, String destination, String currency) {}

  /** The pair of queued transaction {@code transactionId}, if it exists. */
  Optional<Pair> pairOf(String transactionId);

  /**
   * Pending queued transactions of {@code pair} (not yet processed) saved with {@code lane}: what a
   * lane change waits for (hot-accounts spec §8). A row another request has not committed yet is
   * not counted, so the wait makes reordering rare, not impossible (ADR 0008).
   */
  long pendingOnPair(Pair pair, QueueLane lane);
}
