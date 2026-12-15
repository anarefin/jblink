package com.jblink.ledger.service.domain;

import java.math.BigDecimal;

/**
 * When the funds check subtracts the source's {@code queued_debit} (03 §6, D-14): always on the
 * sync ({@code skip_queue}) path, on the worker path only under {@code enable-queued-checks}, and
 * never for an unlimited overdraft ({@code allow_overdraft} with limit 0), which passes without the
 * lookup.
 */
public final class QueuedDebitRule {

  private QueuedDebitRule() {}

  public static boolean applies(
      boolean syncPath,
      boolean queuedChecksEnabled,
      boolean allowOverdraft,
      BigDecimal overdraftLimit) {
    if (allowOverdraft && overdraftLimit.signum() == 0) {
      return false;
    }
    return syncPath || queuedChecksEnabled;
  }
}
