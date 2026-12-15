package com.jblink.ledger.service.model;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions/bulk} (05 §5, 03 §11), validated at the boundary: every item passed the
 * {@code POST /transactions} rules.
 *
 * @param transactions the items in request order; a split item's entry is its {@link
 *     NewSplitTransaction#transaction()}
 * @param inflight when set, every item is a hold (BK-2)
 * @param atomic a failure rolls back every item already processed (BK-4); it is the batch's flag,
 *     and sets every item's {@code atomic}
 * @param skipQueue when set, every item is applied synchronously (BK-2)
 * @param splits the split items (03 §5) by their 0-based position
 */
public record NewBulkTransaction(
    List<NewTransaction> transactions,
    boolean inflight,
    boolean atomic,
    boolean runAsync,
    boolean skipQueue,
    Map<Integer, NewSplitTransaction> splits) {

  public NewBulkTransaction {
    transactions = List.copyOf(transactions);
    splits = Map.copyOf(splits);
    for (var e : splits.entrySet()) {
      if (e.getKey() < 0
          || e.getKey() >= transactions.size()
          || !transactions.get(e.getKey()).equals(e.getValue().transaction())) {
        throw new IllegalArgumentException("split item " + e.getKey() + " is not in the batch");
      }
    }
  }

  /** A batch without split items. */
  public NewBulkTransaction(
      List<NewTransaction> transactions,
      boolean inflight,
      boolean atomic,
      boolean runAsync,
      boolean skipQueue) {
    this(transactions, inflight, atomic, runAsync, skipQueue, Map.of());
  }

  /**
   * The most legs the batch records: one per plain item, and for a split item one per entry on its
   * split side (an upper bound: a zero sync leg is dropped).
   */
  public long legs() {
    long legs = (long) transactions.size() - splits.size();
    for (NewSplitTransaction split : splits.values()) {
      legs += split.sources().size() + split.destinations().size();
    }
    return legs;
  }

  /** The split item at {@code index}, if it is one. */
  public @Nullable NewSplitTransaction split(int index) {
    return splits.get(index);
  }
}
