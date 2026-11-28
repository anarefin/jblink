package com.jblink.ledger.service.model;

/**
 * The outcome of {@code POST /transactions}.
 *
 * @param replayed the reference was already stored with the same request fingerprint, and {@code
 *     transaction} is that stored row as it is now; nothing was written (TE-2a, D-13)
 */
public record RecordedTransaction(Transaction transaction, boolean replayed) {

  public static RecordedTransaction created(Transaction transaction) {
    return new RecordedTransaction(transaction, false);
  }

  public static RecordedTransaction replayed(Transaction transaction) {
    return new RecordedTransaction(transaction, true);
  }
}
