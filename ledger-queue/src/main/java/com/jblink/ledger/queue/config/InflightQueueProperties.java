package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The inflight-action settings under {@code ledger.queue.*} (09 §1.1), bound beside {@link
 * QueueProperties}.
 *
 * @param inflightWorkers consumers of {@code ledger:q:inflight-commit} per worker instance ({@code
 *     JBLINK_QUEUE_TRANSACTION_WORKER_CONCURRENCY})
 * @param inflightActionTtl how long a queued action's pending marker lives at most; it is cleared
 *     as soon as the action is final, and bounds how long a lost action blocks its hold (409)
 */
@ConfigurationProperties("ledger.queue")
public record InflightQueueProperties(
    @DefaultValue("4") int inflightWorkers, @DefaultValue("1h") Duration inflightActionTtl) {

  public InflightQueueProperties {
    if (inflightWorkers < 1) {
      throw new IllegalArgumentException("ledger.queue.inflight-workers must be >= 1");
    }
    if (inflightActionTtl.isNegative() || inflightActionTtl.isZero()) {
      throw new IllegalArgumentException("ledger.queue.inflight-action-ttl must be positive");
    }
  }
}
