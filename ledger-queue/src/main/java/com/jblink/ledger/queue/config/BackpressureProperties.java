package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.queue.backpressure.*} (04 §7, 09 §1.1).
 *
 * @param enabled {@code JBLINK_QUEUE_ENABLE_BACKPRESSURE}
 * @param memoryPercent refuse queued transactions once Redis {@code used_memory / maxmemory}
 *     reaches this percentage ({@code JBLINK_QUEUE_BACKPRESSURE_MEMORY_PERCENT}); no {@code
 *     maxmemory} means no memory limit
 * @param maxPendingTasks refuse once pending + delayed + retry entries across the transaction
 *     queues reach this; 0 turns the check off ({@code
 *     JBLINK_QUEUE_BACKPRESSURE_MAX_PENDING_TASKS})
 * @param checkInterval how long one verdict is reused ({@code
 *     JBLINK_QUEUE_BACKPRESSURE_CHECK_INTERVAL})
 */
@ConfigurationProperties("ledger.queue.backpressure")
public record BackpressureProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("85") int memoryPercent,
    @DefaultValue("0") long maxPendingTasks,
    @DefaultValue("500ms") Duration checkInterval) {

  public BackpressureProperties {
    if (memoryPercent < 1 || memoryPercent > 100) {
      throw new IllegalArgumentException(
          "ledger.queue.backpressure.memory-percent must be between 1 and 100");
    }
    if (maxPendingTasks < 0 || checkInterval.isNegative()) {
      throw new IllegalArgumentException(
          "ledger.queue.backpressure.max-pending-tasks and check-interval must not be negative");
    }
  }
}
