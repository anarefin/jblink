package com.jblink.ledger.service.model;

import java.util.List;

/**
 * {@code POST /transactions/bulk} (05 §5, 03 §11), validated at the boundary: every item passed the
 * {@code POST /transactions} rules, and none is a split.
 *
 * @param inflight when set, every item is a hold (BK-2)
 * @param atomic a failure rolls back every item already processed (BK-4); it is the batch's flag,
 *     and sets every item's {@code atomic}
 * @param skipQueue when set, every item is applied synchronously (BK-2)
 */
public record NewBulkTransaction(
    List<NewTransaction> transactions,
    boolean inflight,
    boolean atomic,
    boolean runAsync,
    boolean skipQueue) {

  public NewBulkTransaction {
    transactions = List.copyOf(transactions);
  }
}
