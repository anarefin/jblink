package com.jblink.ledger.queue.lease;

/** How many partition leases one instance may hold (04 §4): {@code ceil(N / instances) + 1}. */
public final class LeaseBudget {

  private LeaseBudget() {}

  /**
   * The most leases one of {@code liveInstances} instances may hold over {@code partitions}
   * partitions, never more than there are partitions. A count below 1 is read as 1 (this instance).
   */
  public static int max(int partitions, int liveInstances) {
    if (partitions < 1) {
      throw new IllegalArgumentException("partitions must be >= 1");
    }
    int instances = Math.max(1, liveInstances);
    int share = (partitions + instances - 1) / instances;
    return Math.min(partitions, share + 1);
  }
}
