package com.jblink.ledger.web.dto.response;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 200 of a request sent with {@code dry_run: true} (03 §10; Jblink {@code TransactionPreview}).
 * Every key is always present ({@code null} or empty when it does not apply), and every integer
 * amount is a JSON number in minor units (API-4); {@code amount} is the exact major-unit decimal.
 */
public record TransactionPreviewResponse(
    boolean dryRun,
    boolean wouldApply,
    @Nullable Rejection rejection,
    @Nullable String operation,
    @Nullable String status,
    @Nullable String reference,
    @Nullable String currency,
    BigDecimal amount,
    BigInteger preciseAmount,
    long precision,
    List<Balance> balances,
    List<Leg> legs,
    List<String> notes) {

  /** The code, reason and message a real call would answer with. */
  public record Rejection(String code, String reason, String message) {}

  /** One balance before ({@code current_*}) and after ({@code resulting_*}). */
  public record Balance(
      String balanceId,
      String role,
      String currency,
      boolean virtual,
      BigInteger currentBalance,
      BigInteger currentAvailable,
      BigInteger currentCreditBalance,
      BigInteger currentDebitBalance,
      BigInteger currentInflightDebitBalance,
      BigInteger currentInflightCreditBalance,
      BigInteger resultingBalance,
      BigInteger resultingAvailable,
      BigInteger resultingCreditBalance,
      BigInteger resultingDebitBalance,
      BigInteger resultingInflightDebitBalance,
      BigInteger resultingInflightCreditBalance) {}

  /** One leg with its computed amount. */
  public record Leg(
      String identifier,
      String role,
      @Nullable String reference,
      BigInteger preciseAmount,
      BigDecimal amount) {}
}
