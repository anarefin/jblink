package com.jblink.ledger.archfixture.queue.consumer;

import org.springframework.transaction.annotation.Transactional;

/** Violates: @Transactional outside the service layer. */
public class TransactionalConsumer {
  @Transactional
  public void consume() {}
}
