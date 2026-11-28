package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionResult;
import com.jblink.ledger.service.model.InflightActionTask;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.model.TaskOutcome;

/**
 * Commit and void of inflight holds (03 §7, IF-2..IF-9), a port of Jblink {@code
 * transaction_inflight.go}. Holds themselves are recorded by {@link TransactionService} with {@code
 * inflight: true}.
 */
public interface InflightService {

  /**
   * {@code PUT /transactions/inflight/{id}} for the bound tenant. With {@code skip_queue} the
   * action runs now and the child row is returned (IF-9); otherwise it is queued and the
   * still-INFLIGHT hold is returned with {@code queued} (IF-7). Repeating an action with the same
   * reference returns the earlier child without a second effect (IF-8).
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TXN_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code TXN_NOT_INFLIGHT}, {@code
   *     TXN_INVALID_AMOUNT}, {@code TXN_COMMIT_AMOUNT_EXCEEDED}, {@code TXN_INSUFFICIENT_FUNDS}
   * @throws com.jblink.ledger.common.exception.ConflictException {@code TXN_ALREADY_COMMITTED},
   *     {@code TXN_ALREADY_VOIDED}, {@code TXN_DUPLICATE_REFERENCE} (the reference is taken by a
   *     different action), {@code GEN_CONFLICT} (an action is already queued for the transaction)
   * @throws com.jblink.ledger.common.exception.ResourceLockedException {@code GEN_RESOURCE_LOCKED}
   */
  InflightActionResult act(InflightActionRequest request);

  /**
   * Runs a queued action for its tenant (Jblink {@code RunInflightActionByParent}): every inflight
   * leg of the target is settled with its deterministic child reference, so a redelivered task has
   * no second effect. Legs already settled, voided or no longer inflight are skipped; the outcome
   * is {@link TaskOutcome.Kind#FAILED} only for a transient failure worth redelivering.
   */
  TaskOutcome runQueued(InflightActionTask task);

  /**
   * Fires an auto-void or auto-commit timer for its tenant (IF-11; ticket 21): the remainder of
   * every INFLIGHT leg the timer names is voided or committed exactly as a manual action does,
   * under the same {@code inflight-action} lock and with a deterministic child reference ({@link
   * InflightTimer#childReference}), so a redelivered timer, or one racing a manual action, has one
   * effect. A hold already settled, voided, not inflight or unknown is {@link
   * TaskOutcome.Kind#ALREADY_PROCESSED}; {@link TaskOutcome.Kind#FAILED} means retry later (lock
   * contention, or a manual queued action still pending on the hold).
   */
  TaskOutcome runTimer(InflightTimer timer);
}
