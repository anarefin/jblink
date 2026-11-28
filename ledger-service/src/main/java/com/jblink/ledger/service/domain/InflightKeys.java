package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.model.InflightAction;
import org.jspecify.annotations.Nullable;

/**
 * Names used by inflight actions (03 §7, 04 §2, §3.1; ruling 9): the queue, the per-hold
 * serialization lock and pending marker, and the child references (IF-5).
 */
public final class InflightKeys {

  /** The queued-action stream (09 §1.1 {@code ledger.queue.names.inflight-commit}). */
  public static final String STREAM = "ledger:q:inflight-commit";

  private InflightKeys() {}

  /**
   * The lock {@code inflight-action:{tenant}:{txnId}} (04 §2) that serializes actions on one
   * inflight row, under the tenant's key prefix.
   */
  public static String lock(String tenantId, String transactionId) {
    return RedisKeys.inflightActionLock(tenantId, transactionId);
  }

  /** The marker of the pending queued action on {@code transactionId} (IF-7: one at a time). */
  public static String pending(String tenantId, String transactionId) {
    return RedisKeys.inflightActionPending(tenantId, transactionId);
  }

  /**
   * IF-5: the reference of the child an action writes on {@code legId}, or {@code null} when it
   * gets a fresh {@code ref_} id.
   *
   * <ul>
   *   <li>the caller's reference when the action covers one leg, on both paths, so a sync and a
   *       queued action with one reference meet on {@code uq_txn_reference};
   *   <li>{@code <leg>_<commit|void>_<reference>} when it covers several legs;
   *   <li>without a reference, {@code <leg>_<commit|void>_<actionId>} for a queued action, and a
   *       fresh {@code ref_} id ({@code null} here) for a sync one.
   * </ul>
   */
  public static @Nullable String childReference(
      String legId,
      InflightAction action,
      @Nullable String reference,
      @Nullable String actionId,
      int legs) {
    if (reference != null) {
      return legs == 1 ? reference : deterministic(legId, action, reference);
    }
    return actionId == null ? null : deterministic(legId, action, actionId);
  }

  /** Jblink {@code inflightActionReference}: {@code <leg>_<action>_<actionId>}. */
  public static String deterministic(String legId, InflightAction action, String actionId) {
    return legId + "_" + action.wire() + "_" + actionId;
  }
}
