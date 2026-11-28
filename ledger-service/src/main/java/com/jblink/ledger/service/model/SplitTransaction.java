package com.jblink.ledger.service.model;

import java.util.List;

/**
 * The answer to a split (03 §5 step 10): the original transaction, which is not stored on the sync
 * path, and the request's distributions with each leg's {@code transaction_id} written back.
 *
 * @param replayed the bare reference was already stored with this request's fingerprint, and {@code
 *     transaction} is that row as it is now (03 §3.1); nothing was written
 */
public record SplitTransaction(
    Transaction transaction,
    List<Distribution> sources,
    List<Distribution> destinations,
    boolean replayed) {

  public SplitTransaction {
    sources = List.copyOf(sources);
    destinations = List.copyOf(destinations);
  }
}
