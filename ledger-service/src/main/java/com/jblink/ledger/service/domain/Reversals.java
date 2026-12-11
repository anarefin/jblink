package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Linked reversal rules (jledger 06, Q4, D-106): committed money is never edited, so a correction
 * is a new transaction that moves the same amount back. A reversal is linked to its original by the
 * server-set {@code parent_transaction} column and the reference {@code <original>_reversal}; its
 * {@code meta_data.reversal_of} names the original for readers, but is never used for matching.
 */
public final class Reversals {

  public static final String REFERENCE_SUFFIX = "_reversal";
  public static final String REVERSAL_OF = "reversal_of";

  private Reversals() {}

  /** {@code <original_txn_id>_reversal}. */
  public static String reference(String originalTransactionId) {
    return originalTransactionId + REFERENCE_SUFFIX;
  }

  /** Whether a row with {@code reference} and {@code parentTransaction} is a reversal row. */
  public static boolean isReversal(String reference, @Nullable String parentTransaction) {
    return parentTransaction != null && reference.equals(reference(parentTransaction));
  }

  /** Only APPLIED transactions are reversed. */
  public static boolean reversible(TransactionStatus status) {
    return status == TransactionStatus.APPLIED;
  }

  /** 409 {@code TXN_ALREADY_REVERSED}: the original already has its reversal or its refund. */
  public static ConflictException alreadyReversed(String transactionId) {
    return new ConflictException(
        ErrorCode.TXN_ALREADY_REVERSED,
        "transaction %s has already been reversed or refunded".formatted(transactionId));
  }

  /** 400 {@code TXN_INVALID_STATUS_ACTION}: the target is not APPLIED. */
  public static ValidationException invalidStatus(String transactionId, TransactionStatus status) {
    return new ValidationException(
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "transaction %s cannot be reversed in status %s (only APPLIED)"
            .formatted(transactionId, status));
  }

  /** 400 {@code TXN_INVALID_STATUS_ACTION}: a reversal is never reversed. */
  public static ValidationException reversalOfReversal(String transactionId) {
    return new ValidationException(
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "transaction %s is itself a reversal and cannot be reversed".formatted(transactionId));
  }

  /** 400 {@code TXN_INVALID_STATUS_ACTION}: a split or bulk parent has no row; reverse each leg. */
  public static ValidationException parentNotReversible(String transactionId) {
    return new ValidationException(
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "%s is a split or bulk parent; reverse each leg instead".formatted(transactionId));
  }

  /**
   * The request that reverses {@code original}: source and destination swapped, reference {@link
   * #reference}, the same precise amount, precision and currency, applied at once ({@code
   * skip_queue}), and {@code allow_overdraft} so a correction can always be posted (as a refund).
   * Its {@code meta_data} is only {@code {reversal_of: <original>}}.
   */
  public static NewTransaction of(Transaction original) {
    return new NewTransaction(
        null,
        original.preciseAmount(),
        original.precision(),
        reference(original.transactionId()),
        "Reversal of " + original.transactionId(),
        original.currency(),
        Objects.requireNonNull(original.destination(), "original has no destination"),
        Objects.requireNonNull(original.source(), "original has no source"),
        true,
        BigDecimal.ZERO,
        false,
        false,
        true,
        null,
        null,
        null,
        null,
        Map.of(REVERSAL_OF, original.transactionId()));
  }
}
