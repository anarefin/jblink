package com.jblink.ledger.queue.config;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueueProperties;
import com.jblink.ledger.queue.webhook.WebhookDispatcher;
import com.jblink.ledger.queue.webhook.WebhookWorker;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.WebhookBodies;
import com.jblink.ledger.service.WebhookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Webhooks (ticket 26; 08 §1): the {@code WEBHOOK} outbox dispatcher onto {@code ledger:q:webhook}
 * on every instance; the delivery consumers ({@code ledger.queue.webhook-concurrency}) and the
 * mover of the backoff ZSET {@code ledger:q:webhook-delayed} under {@code
 * ledger.queue.worker.enabled=true} (the {@code worker} profile). The HTTP side is the {@link
 * WebhookTransport} bean of {@code ledger-integration}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WebhookQueueProperties.class)
public class QueueWebhookConfiguration {

  /** The metric tag and lock suffix of {@code RedisKeys.Global.webhookDelayed()}. */
  public static final String DELAYED_NAME = "webhook-delayed";

  @Bean
  WebhookDispatcher webhookDispatcher(
      RedissonClient redisson,
      TenantService tenants,
      WebhookBodies bodies,
      ObjectProvider<MeterRegistry> meters) {
    return new WebhookDispatcher(
        redisson, tenants, bodies, meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  DelayedQueue webhookRetryQueue(RedissonClient redisson) {
    return new DelayedQueue(redisson, RedisKeys.Global.webhookDelayed());
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  DelayedMover webhookRetryMover(
      RedissonClient redisson,
      @Qualifier("webhookRetryQueue") DelayedQueue webhookRetryQueue,
      DelayedQueueProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new DelayedMover(
        redisson,
        webhookRetryQueue,
        DELAYED_NAME,
        properties,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  WebhookWorker webhookWorker(
      RedissonClient redisson,
      TenantService tenants,
      ObjectProvider<WebhookTransport> transports,
      @Qualifier("webhookRetryQueue") DelayedQueue webhookRetryQueue,
      WebhookProperties webhook,
      QueueProperties properties,
      WebhookQueueProperties queue,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    QueueProperties.Worker worker = properties.worker();
    return new WebhookWorker(
        redisson,
        tenants,
        transports,
        webhookRetryQueue,
        webhook,
        worker.consumerGroup(),
        worker.resolvedInstanceId(),
        queue.webhookConcurrency(),
        worker.visibilityTimeout(),
        worker.pollTimeout(),
        worker.shutdownTimeout(),
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
