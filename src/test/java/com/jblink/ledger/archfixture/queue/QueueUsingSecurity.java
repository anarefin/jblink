package com.jblink.ledger.archfixture.queue;

import com.jblink.ledger.archfixture.security.SecurityUsingQueue;

/** Violates: queue depends on security, closing a queue <-> security package cycle. */
public class QueueUsingSecurity {
  public SecurityUsingQueue security() {
    return new SecurityUsingQueue();
  }
}
