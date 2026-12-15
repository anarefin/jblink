package com.jblink.ledger.service.model;

import java.math.BigInteger;

/**
 * A balance's pending queued sums (01 §3.2, 03 §9), computed on read and never stored: what its
 * QUEUED debits and credits will move once the worker applies them.
 */
public record QueuedAmounts(BigInteger queuedDebitBalance, BigInteger queuedCreditBalance) {

  /**
   * Parses the sums as the database returns them (Jblink {@code GetQueuedAmounts}).
   *
   * @throws IllegalStateException when either is not an integer
   */
  public static QueuedAmounts parse(String queuedDebit, String queuedCredit) {
    return new QueuedAmounts(
        parseAmount(queuedDebit, "debit"), parseAmount(queuedCredit, "credit"));
  }

  /**
   * One sum as the database returns it.
   *
   * @param side {@code debit} or {@code credit}, for the message
   * @throws IllegalStateException when it is not an integer
   */
  public static BigInteger parseAmount(String sum, String side) {
    try {
      return new BigInteger(sum);
    } catch (NumberFormatException e) {
      throw new IllegalStateException(
          "failed to parse queued %s amount: %s".formatted(side, sum), e);
    }
  }
}
