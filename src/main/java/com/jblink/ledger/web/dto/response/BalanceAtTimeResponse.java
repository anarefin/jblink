package com.jblink.ledger.web.dto.response;

import java.math.BigInteger;
import java.time.Instant;

/**
 * {@code GET /balances/{id}/at} (05 §3, 03 §12; Jblink {@code api/balance.go GetBalanceAtTime}).
 *
 * @param timestamp the instant asked for, in UTC
 */
public record BalanceAtTimeResponse(Amounts balance, Instant timestamp, boolean fromSource) {

  /** The historical sums; inflight values are not reconstructed. */
  public record Amounts(
      BigInteger balance,
      BigInteger debitBalance,
      BigInteger creditBalance,
      String currency,
      String balanceId) {}
}
