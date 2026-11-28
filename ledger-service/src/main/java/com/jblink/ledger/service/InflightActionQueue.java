package com.jblink.ledger.service;

import com.jblink.ledger.service.model.InflightActionTask;

/**
 * Where queued inflight actions go (03 §7 IF-7, 04 §3.1): the stream {@code
 * ledger:q:inflight-commit}, consumed by {@code ledger.queue.inflight-workers} workers. An adapter
 * in {@code ledger-queue} implements it on Redis.
 */
public interface InflightActionQueue {

  /**
   * Enqueues {@code task} under its task id {@code inflight-action:<txnId>}.
   *
   * @return {@code false}, enqueuing nothing, when an action for the same transaction is still
   *     pending
   */
  boolean enqueue(InflightActionTask task);
}
