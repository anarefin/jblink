package com.jblink.ledger.queue.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The webhook queue settings under {@code ledger.queue.*} (09 §1.1), bound beside {@link
 * QueueProperties}.
 *
 * @param webhookConcurrency consumers of {@code ledger:q:webhook} per worker instance ({@code
 *     JBLINK_QUEUE_WEBHOOK_CONCURRENCY})
 */
@ConfigurationProperties("ledger.queue")
public record WebhookQueueProperties(@DefaultValue("20") int webhookConcurrency) {

  public WebhookQueueProperties {
    if (webhookConcurrency < 1) {
      throw new IllegalArgumentException("ledger.queue.webhook-concurrency must be >= 1");
    }
  }
}
