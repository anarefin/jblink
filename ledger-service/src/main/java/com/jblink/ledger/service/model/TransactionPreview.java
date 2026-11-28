package com.jblink.ledger.service.model;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.FundsCheck;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The projected effect of a request evaluated with {@code dry_run} and never applied (03 §10;
 * Jblink {@code model/transaction_preview.go}). Nothing behind it was written, locked or emitted.
 *
 * @param wouldApply whether a real call would apply against the balances as they stand now
 * @param rejection why not, with the code a real call would return; {@code null} when it would
 *     apply, or when a real call would only replay an earlier result (see {@code notes})
 * @param operation {@code commit} or {@code void} for an inflight action, else {@code null}
 * @param status the status the resulting row would carry; {@code null} unless {@code wouldApply}
 * @param amount the total in major units, exact
 * @param preciseAmount the total in minor units
 * @param balances each balance touched, before and after, in the order first touched
 * @param legs the split legs (or the legs of a parent being refunded or settled)
 * @param notes advisory facts that are not rejections
 */
public record TransactionPreview(
    boolean wouldApply,
    @Nullable Rejection rejection,
    @Nullable String operation,
    @Nullable TransactionStatus status,
    @Nullable String reference,
    @Nullable String currency,
    BigDecimal amount,
    BigInteger preciseAmount,
    long precision,
    List<BalanceProjection> balances,
    List<LegProjection> legs,
    List<String> notes) {

  public TransactionPreview {
    balances = List.copyOf(balances);
    legs = List.copyOf(legs);
    notes = List.copyOf(notes);
    if (!wouldApply) {
      // Jblink Finalize: a projection that would not apply has no resulting status.
      status = null;
    }
  }

  /**
   * Why a projection would not apply.
   *
   * @param code the code a real call would answer with
   * @param reason a short category (Jblink {@code categorizeRejectionReason}): {@code
   *     insufficient_funds}, {@code overdraft_limit}, or the code without its prefix in lower case
   * @param message the message a real call would answer with
   */
  public record Rejection(ErrorCode code, String reason, String message) {

    public static Rejection of(LedgerException e) {
      return new Rejection(e.code(), reason(e), ErrorEnvelope.clientMessage(e));
    }

    private static String reason(LedgerException e) {
      if (e.code() == ErrorCode.TXN_INSUFFICIENT_FUNDS) {
        return FundsCheck.OVERDRAFT_LIMIT_EXCEEDED.equals(e.getMessage())
            ? "overdraft_limit"
            : "insufficient_funds";
      }
      String name = e.code().name();
      int prefix = name.indexOf('_');
      return (prefix < 0 ? name : name.substring(prefix + 1)).toLowerCase(Locale.ROOT);
    }
  }

  /**
   * One balance before and after (Jblink {@code BalanceProjection}).
   *
   * @param role {@code source} or {@code destination}, as the balance was first touched
   * @param virtual an {@code @indicator} that does not exist yet: projected from zero, not created
   * @param queuedDebit the {@code queued_debit} the path's funds check subtracts; zero when it does
   *     not apply
   */
  public record BalanceProjection(
      String balanceId,
      String role,
      String currency,
      boolean virtual,
      BalanceAmounts current,
      BalanceAmounts resulting,
      BigInteger queuedDebit) {

    /** What the funds check sees as spendable (03 §6): balance − inflight debit − queued debit. */
    public static BigInteger available(BalanceAmounts amounts, BigInteger queuedDebit) {
      return amounts.balance().subtract(amounts.inflightDebitBalance()).subtract(queuedDebit);
    }

    public BigInteger currentAvailable() {
      return available(current, queuedDebit);
    }

    public BigInteger resultingAvailable() {
      return available(resulting, queuedDebit);
    }
  }

  /**
   * One leg: of a split, the balance on the split side; of a refund or inflight parent, the leg's
   * transaction id.
   */
  public record LegProjection(
      String identifier,
      String role,
      @Nullable String reference,
      BigInteger preciseAmount,
      BigDecimal amount) {}
}
