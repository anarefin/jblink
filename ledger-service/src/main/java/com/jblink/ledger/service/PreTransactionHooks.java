package com.jblink.ledger.service;

import com.jblink.ledger.service.model.Transaction;

/**
 * The single dispatch point of {@code PRE_TRANSACTION} hooks (08 §2, D-12, 03 §4 step 3), called at
 * the start of executing each transaction, before its balance locks are taken.
 *
 * <p>The default implementation queues each active pre-transaction hook and returns at once, as
 * Jblink does: a hook never blocks, delays or changes the transaction, and a failure to queue is
 * logged only. A later blocking mode ({@code ledger.hooks.pre-blocking=true}, out of scope for now)
 * would implement this interface by calling the hooks synchronously and throwing to reject the
 * transaction when one answers {@code success=false}.
 */
public interface PreTransactionHooks {

  /** Called with {@code transaction} as it is about to be applied in {@code tenantId}. */
  void beforeExecution(String tenantId, Transaction transaction);
}
