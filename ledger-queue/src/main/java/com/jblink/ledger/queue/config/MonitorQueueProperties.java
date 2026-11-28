package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Balance-monitor evaluation settings under {@code ledger.queue.monitor.*} (ticket 28; 04 §9, 08
 * §3).
 *
 * @param concurrency evaluations of {@code MONITOR_EVAL} events running at once per instance
 *     (Jblink's pool of 32, {@code transaction.go:48})
 * @param acquireTimeout how long a delivery waits for a free slot before it fails and the relay
 *     retries it
 */
@ConfigurationProperties("ledger.queue.monitor")
public record MonitorQueueProperties(
    @DefaultValue("32") int concurrency, @DefaultValue("5s") Duration acquireTimeout) {

  public MonitorQueueProperties {
    if (concurrency < 1) {
      throw new IllegalArgumentException("ledger.queue.monitor.concurrency must be >= 1");
    }
    if (acquireTimeout.isNegative()) {
      throw new IllegalArgumentException("ledger.queue.monitor.acquire-timeout must be >= 0");
    }
  }
}
