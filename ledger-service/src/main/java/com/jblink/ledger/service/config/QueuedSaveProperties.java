package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.queue.max-concurrent-saves} and {@code ledger.queue.save-wait-timeout} (04 §9,
 * Jblink {@code transaction.go:44}; {@code JBLINK_QUEUE_MAX_CONCURRENT_SAVES}, {@code
 * JBLINK_QUEUE_SAVE_WAIT_TIMEOUT}), bound apart from the queue module's {@code QueueProperties}
 * under the same prefix, because the queued save happens in this module.
 *
 * @param maxConcurrentSaves how many queued saves (a split's legs count as one) run at once in this
 *     process; the rest wait for a slot
 * @param saveWaitTimeout how long a queued request waits for a slot before it is refused with 503
 *     {@code QUEUE_BACKPRESSURE}, having saved nothing; 0 refuses at once when every slot is taken
 */
@ConfigurationProperties("ledger.queue")
public record QueuedSaveProperties(
    @DefaultValue("20") int maxConcurrentSaves, @DefaultValue("2s") Duration saveWaitTimeout) {

  public QueuedSaveProperties {
    if (maxConcurrentSaves < 1) {
      throw new IllegalArgumentException("ledger.queue.max-concurrent-saves must be >= 1");
    }
    if (saveWaitTimeout.isNegative()) {
      throw new IllegalArgumentException("ledger.queue.save-wait-timeout must be >= 0");
    }
  }
}
