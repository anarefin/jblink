package com.jblink.ledger.service;

import com.jblink.ledger.service.model.HookCall;

/**
 * Queues a hook call for the hook workers (08 §2; implemented in {@code ledger-queue} over {@code
 * ledger:q:hook}). Returns once the call is queued, never waiting for the hook.
 */
public interface HookQueue {

  /**
   * Queues {@code call}.
   *
   * @throws RuntimeException if the call could not be queued
   */
  void enqueue(HookCall call);
}
