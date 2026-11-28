package com.jblink.ledger.web.dto.response;

import java.math.BigInteger;
import java.util.List;

/** {@code GET /balances/{id}/lineage} (05 §3; Blnk {@code BalanceLineage}, in its field order). */
public record BalanceLineageResponse(
    String balanceId,
    BigInteger totalWithLineage,
    String aggregateBalanceId,
    List<Provider> providers) {

  /** Blnk {@code ProviderBreakdown}. */
  public record Provider(
      String provider,
      BigInteger amount,
      BigInteger available,
      BigInteger spent,
      String shadowBalanceId) {}
}
