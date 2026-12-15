package com.jblink.ledger.service.model;

/**
 * The answer to {@code POST /transactions}: the stored row, and whether it was written by an
 * earlier request with the same reference and fingerprint (03 §3.1, TE-2a). A replay wrote nothing.
 */
public record RecordedTransaction(Transaction transaction, boolean replayed) {

  public static RecordedTransaction created(Transaction transaction) {
    return new RecordedTransaction(transaction, false);
  }

  public static RecordedTransaction replayed(Transaction transaction) {
    return new RecordedTransaction(transaction, true);
  }
}
