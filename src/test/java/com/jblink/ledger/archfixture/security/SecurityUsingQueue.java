package com.jblink.ledger.archfixture.security;

import com.jblink.ledger.archfixture.queue.QueueUsingSecurity;

/** Violates: security depends on queue (security may use only common and service). */
public class SecurityUsingQueue {
  public QueueUsingSecurity queue() {
    return new QueueUsingSecurity();
  }
}
