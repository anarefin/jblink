package com.jblink.ledger.service.model;

import java.math.BigInteger;
import java.time.Instant;

/**
 * A balance as it was at {@code timestamp} (03 §12). Inflight sums are not reconstructed.
 *
 * @param timestamp the instant asked for, in UTC
 * @param fromSource whether the replay was asked to start from zero rather than a snapshot
 */
public record BalanceAtTime(
    String balanceId,
    String currency,
    BigInteger creditBalance,
    BigInteger debitBalance,
    Instant timestamp,
    boolean fromSource) {

  /** BAL-1: {@code credit_balance − debit_balance}. */
  public BigInteger balance() {
    return creditBalance.subtract(debitBalance);
  }
}
