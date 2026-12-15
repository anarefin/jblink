package com.jblink.ledger.service.model;

/**
 * The answer to an inflight action: the child row it wrote (or an earlier identical action wrote,
 * IF-8), or, when {@code queued}, the hold as it still is, INFLIGHT (IF-7).
 */
public record InflightActionResult(Transaction transaction, boolean queued) {

  public static InflightActionResult applied(Transaction child) {
    return new InflightActionResult(child, false);
  }

  public static InflightActionResult queued(Transaction hold) {
    return new InflightActionResult(hold, true);
  }
}
