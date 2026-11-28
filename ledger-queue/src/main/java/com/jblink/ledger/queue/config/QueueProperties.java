package com.jblink.ledger.queue.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.queue.*} (09 §1.1). Later queue tickets add their settings here.
 *
 * @param numberOfQueues the partition count N of {@code ledger:q:txn:{1..N}} ({@code
 *     BLNK_QUEUE_NUMBER_OF_QUEUES}); changing it moves sources between partitions, so drain the
 *     queues first
 */
@ConfigurationProperties("ledger.queue")
public record QueueProperties(@DefaultValue("20") int numberOfQueues) {

  public QueueProperties {
    if (numberOfQueues < 1) {
      throw new IllegalArgumentException("ledger.queue.number-of-queues must be >= 1");
    }
  }
}
