package com.jblink.ledger.service.domain;

import java.nio.charset.StandardCharsets;

/**
 * The queue partition of a transaction (04 §3.1, Jblink {@code queue.go:359-398}): {@code
 * (fnv1a32(source_balance_id) mod N) + 1}. Only the source is hashed, as UTF-8 bytes. Go's {@code
 * int(Sum32())} is non-negative on 64-bit platforms, so the hash is taken unsigned here.
 */
public final class Partitions {

  /** The partition streams are {@code ledger:q:txn:{p}} (ADR 0001). */
  public static final String STREAM_PREFIX = "ledger:q:txn:";

  private static final long OFFSET_BASIS = 0x811c9dc5L;
  private static final long PRIME = 0x01000193L;
  private static final long MASK = 0xffffffffL;

  private Partitions() {}

  /** The 32-bit FNV-1a hash of {@code value}, as an unsigned value. */
  public static long fnv1a32(String value) {
    long hash = OFFSET_BASIS;
    for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
      hash ^= b & 0xff;
      hash = (hash * PRIME) & MASK;
    }
    return hash;
  }

  /** The 1-based partition of {@code sourceBalanceId} among {@code numberOfQueues}. */
  public static int of(String sourceBalanceId, int numberOfQueues) {
    if (numberOfQueues < 1) {
      throw new IllegalArgumentException("ledger.queue.number-of-queues must be >= 1");
    }
    return (int) (fnv1a32(sourceBalanceId) % numberOfQueues) + 1;
  }

  /**
   * The pseudo-partition of the hot-pair lane {@code ledger:q:txn:hot} (04 §3.6, ticket 19): its
   * consumer, lease, retry stream and dead-letter count use this number.
   */
  public static final int HOT_LANE = 0;

  /** The stream of {@code partition}; {@link #HOT_LANE} is {@code ledger:q:txn:hot}. */
  public static String stream(int partition) {
    return partition == HOT_LANE ? STREAM_PREFIX + "hot" : STREAM_PREFIX + partition;
  }
}
