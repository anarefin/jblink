package com.jblink.ledger.service.model;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A balance as clients see it (01 §3.2): amounts in minor units, the general ledger shown as {@code
 * general_ledger_id}.
 *
 * @param precision the fixed precision (D-15), or {@code null} while unset
 * @param ledger the embedded ledger, when {@code include[]=ledger} asked for it
 */
public record Balance(
    String balanceId,
    String ledgerId,
    @Nullable String identityId,
    @Nullable String indicator,
    String currency,
    @Nullable Long precision,
    BigInteger balance,
    BigInteger creditBalance,
    BigInteger debitBalance,
    BigInteger inflightBalance,
    BigInteger inflightCreditBalance,
    BigInteger inflightDebitBalance,
    long version,
    boolean trackFundLineage,
    String allocationStrategy,
    @Nullable Instant inflightExpiresAt,
    Instant createdAt,
    Map<String, Object> metaData,
    @Nullable Ledger ledger,
    @Nullable Integer shardCount) {

  public Balance {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  /** This balance with {@code embedded} as its ledger. */
  public Balance withLedger(Ledger embedded) {
    return new Balance(
        balanceId,
        ledgerId,
        identityId,
        indicator,
        currency,
        precision,
        balance,
        creditBalance,
        debitBalance,
        inflightBalance,
        inflightCreditBalance,
        inflightDebitBalance,
        version,
        trackFundLineage,
        allocationStrategy,
        inflightExpiresAt,
        createdAt,
        metaData,
        embedded,
        shardCount);
  }

  /** An ordinary (not hot) balance; {@code shardCount} is set only for hot ones (D-114). */
  public Balance(
      String balanceId,
      String ledgerId,
      @Nullable String identityId,
      @Nullable String indicator,
      String currency,
      @Nullable Long precision,
      BigInteger balance,
      BigInteger creditBalance,
      BigInteger debitBalance,
      BigInteger inflightBalance,
      BigInteger inflightCreditBalance,
      BigInteger inflightDebitBalance,
      long version,
      boolean trackFundLineage,
      String allocationStrategy,
      @Nullable Instant inflightExpiresAt,
      Instant createdAt,
      Map<String, Object> metaData,
      @Nullable Ledger ledger) {
    this(
        balanceId,
        ledgerId,
        identityId,
        indicator,
        currency,
        precision,
        balance,
        creditBalance,
        debitBalance,
        inflightBalance,
        inflightCreditBalance,
        inflightDebitBalance,
        version,
        trackFundLineage,
        allocationStrategy,
        inflightExpiresAt,
        createdAt,
        metaData,
        ledger,
        null);
  }
}
