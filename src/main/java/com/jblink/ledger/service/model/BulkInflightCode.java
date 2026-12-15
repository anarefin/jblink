package com.jblink.ledger.service.model;

import com.jblink.ledger.common.exception.ErrorCode;
import org.jspecify.annotations.Nullable;

/**
 * The per-item codes of a bulk commit or void (03 §7 IF-12; Jblink {@code classifyInflightError}),
 * chosen from the error code, never from the message (D-3). As in Jblink they are reported as
 * observed: a void of a committed hold is {@link #ALREADY_COMMITTED}.
 */
public enum BulkInflightCode {
  NOT_FOUND,
  ALREADY_VOIDED,
  ALREADY_COMMITTED,
  NOT_INFLIGHT,
  INVALID_AMOUNT,
  LOCKED,
  INTERNAL_ERROR,
  QUEUED,
  ALREADY_QUEUED;

  /** The failure code of an item that failed with {@code code}; {@code null} means unknown. */
  public static BulkInflightCode failure(@Nullable ErrorCode code) {
    if (code == null) {
      return INTERNAL_ERROR;
    }
    return switch (code) {
      case TXN_NOT_FOUND -> NOT_FOUND;
      case TXN_ALREADY_VOIDED -> ALREADY_VOIDED;
      case TXN_ALREADY_COMMITTED -> ALREADY_COMMITTED;
      case TXN_NOT_INFLIGHT -> NOT_INFLIGHT;
      case TXN_INVALID_AMOUNT, TXN_COMMIT_AMOUNT_EXCEEDED -> INVALID_AMOUNT;
      case GEN_RESOURCE_LOCKED -> LOCKED;
      default -> INTERNAL_ERROR;
    };
  }
}
