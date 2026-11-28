package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Refund rules (03 §8; Jblink {@code prepareRefundTransaction}, {@code model.RefundReference}): the
 * reference, the serialization lock, which statuses are refundable, and the request a refund
 * becomes. The refund is then recorded through the normal flow, which rewrites the server-owned
 * flags from its own columns (D-9).
 */
public final class Refunds {

  public static final String REFERENCE_SUFFIX = "_refund";

  private Refunds() {}

  /** {@code <original_txn_id>_refund}. */
  public static String reference(String originalTransactionId) {
    return originalTransactionId + REFERENCE_SUFFIX;
  }

  /** Whether a row with {@code reference} and {@code parentTransaction} is a refund row. */
  public static boolean isRefundOf(String reference, @Nullable String parentTransaction) {
    return parentTransaction != null && reference.equals(reference(parentTransaction));
  }

  /**
   * The lock {@code refund:{tenant}:{txnId}} (04 §2) that serializes refunds of one transaction,
   * under the tenant's key prefix (ruling 9).
   */
  public static String lock(String tenantId, String transactionId) {
    return RedisKeys.refundLock(tenantId, transactionId);
  }

  /** Only APPLIED and VOID transactions are refunded (03 §8). */
  public static boolean refundable(TransactionStatus status) {
    return status == TransactionStatus.APPLIED || status == TransactionStatus.VOID;
  }

  /** 409 {@code TXN_ALREADY_REFUNDED} with Jblink's message (06 §4). */
  public static ConflictException alreadyRefunded(String transactionId) {
    return new ConflictException(
        ErrorCode.TXN_ALREADY_REFUNDED,
        "transaction %s has already been refunded".formatted(transactionId));
  }

  /** 400 {@code TXN_INVALID_STATUS_ACTION} (Jblink {@code validateTransactionForRefund}). */
  public static ValidationException invalidStatus(String transactionId, TransactionStatus status) {
    return new ValidationException(
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "transaction %s cannot be refunded in status %s (only APPLIED or VOID)"
            .formatted(transactionId, status));
  }

  /**
   * The answer to a refund of parent {@code parentId} from what each leg gave (Jblink {@code
   * reconcileRefundBatchResults}). A leg already refunded, or in a status that is never refunded,
   * is skipped. Any other failure is fatal.
   *
   * <ul>
   *   <li>at least one leg refunded, nothing fatal: the first refund;
   *   <li>at least one leg refunded and a fatal failure: {@code GEN_CONFLICT}, since money moved on
   *       some legs; a retry refunds only what is left;
   *   <li>nothing refunded: the first fatal failure, else {@code TXN_ALREADY_REFUNDED} when a leg
   *       was already refunded, else {@code TXN_INVALID_STATUS_ACTION}.
   * </ul>
   */
  public static <T> T settle(String parentId, List<T> refunded, List<LedgerException> failures) {
    List<LedgerException> fatal = failures.stream().filter(e -> !skippable(e)).toList();
    if (!refunded.isEmpty()) {
      if (fatal.isEmpty()) {
        return refunded.getFirst();
      }
      throw new ConflictException(
          ErrorCode.GEN_CONFLICT,
          "refund of transaction %s was partially applied: %s; retry to refund the remaining legs"
              .formatted(parentId, fatal.getFirst().getMessage()));
    }
    if (!fatal.isEmpty()) {
      throw fatal.getFirst();
    }
    if (failures.stream().anyMatch(e -> e.code() == ErrorCode.TXN_ALREADY_REFUNDED)) {
      throw alreadyRefunded(parentId);
    }
    throw new ValidationException(
        ErrorCode.TXN_INVALID_STATUS_ACTION,
        "transaction %s has nothing to refund (only APPLIED or VOID)".formatted(parentId));
  }

  private static boolean skippable(LedgerException e) {
    return e.code() == ErrorCode.TXN_ALREADY_REFUNDED
        || e.code() == ErrorCode.TXN_INVALID_STATUS_ACTION;
  }

  /**
   * The request that refunds {@code original}: source and destination swapped, reference {@link
   * #reference}, the same precise amount, precision and currency, {@code allow_overdraft} with no
   * limit, inflight when the original is VOID, and the status, schedule and dates reset.
   *
   * @param description replaces the original's unless blank
   * @param metaData merged over a copy of the original's; these keys win
   */
  public static NewTransaction of(
      Transaction original,
      @Nullable String description,
      Map<String, Object> metaData,
      boolean skipQueue) {
    Map<String, Object> merged = new LinkedHashMap<>(original.metaData());
    merged.putAll(metaData);
    String inherited = original.description() == null ? "" : original.description();
    return new NewTransaction(
        null,
        original.preciseAmount(),
        original.precision(),
        reference(original.transactionId()),
        description == null || description.isBlank() ? inherited : description,
        original.currency(),
        Objects.requireNonNull(original.destination(), "original has no destination"),
        Objects.requireNonNull(original.source(), "original has no source"),
        true,
        BigDecimal.ZERO,
        original.status() == TransactionStatus.VOID,
        original.atomic(),
        skipQueue,
        null,
        null,
        null,
        null,
        merged);
  }
}
