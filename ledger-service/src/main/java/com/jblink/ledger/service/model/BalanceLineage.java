package com.jblink.ledger.service.model;

import java.math.BigInteger;
import java.util.List;

/**
 * {@code GET /balances/{id}/lineage} (ticket 38; 05 §3, Jblink {@code BalanceLineage}): the
 * providers whose funds sit in a tracked balance, from its lineage mappings and their shadow
 * balances.
 *
 * @param totalWithLineage Σ {@code available} over the providers
 * @param aggregateBalanceId the identity's aggregate balance, empty when no provider is mapped yet
 */
public record BalanceLineage(
    String balanceId,
    BigInteger totalWithLineage,
    String aggregateBalanceId,
    List<Provider> providers) {

  /**
   * One provider's funds: {@code amount} = shadow debit, {@code spent} = shadow credit, {@code
   * available} = their difference (Jblink {@code calculateProviderBreakdown}).
   */
  public record Provider(
      String provider,
      BigInteger amount,
      BigInteger available,
      BigInteger spent,
      String shadowBalanceId) {}
}
