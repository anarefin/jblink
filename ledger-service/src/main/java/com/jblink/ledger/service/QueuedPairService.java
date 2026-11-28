package com.jblink.ledger.service;

import java.util.Optional;

/**
 * What the hot-pair lane (04 §3.6, ticket 19) reads from Postgres, in the bound tenant: the
 * (source, destination, currency) pair of a queued transaction, and the pair's backlog.
 */
public interface QueuedPairService {

  /** A pair, with the currency as stored. */
  record Pair(String source, String destination, String currency) {}

  /** The pair of queued transaction {@code transactionId}, if the bound tenant has it. */
  Optional<Pair> pairOf(String transactionId);

  /**
   * Pending queued transactions of {@code pair} (no queue copy yet) other than {@code
   * excludedTransactionId}: what a lane change must wait for, so the pair is not reordered.
   */
  long pendingOnPair(Pair pair, String excludedTransactionId);
}
