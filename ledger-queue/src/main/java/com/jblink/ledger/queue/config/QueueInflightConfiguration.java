package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.consumer.InflightActionWorker;
import com.jblink.ledger.queue.producer.RedisInflightActionQueue;
import com.jblink.ledger.service.InflightService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.UUID;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Queued inflight actions (ticket 20; 03 §7 IF-7): the Redis queue on every instance, and its
 * consumers under {@code ledger.queue.worker.enabled=true} (the {@code worker} profile).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InflightQueueProperties.class)
public class QueueInflightConfiguration {

  @Bean
  RedisInflightActionQueue inflightActionQueue(
      RedissonClient redisson,
      InflightQueueProperties inflight,
      ObjectProvider<MeterRegistry> meters) {
    return new RedisInflightActionQueue(
        redisson,
        inflight.inflightActionTtl(),
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  InflightActionWorker inflightActionWorker(
      RedissonClient redisson,
      InflightService service,
      RedisInflightActionQueue queue,
      QueueProperties properties,
      InflightQueueProperties inflight,
      ObjectProvider<MeterRegistry> meters) {
    QueueProperties.Worker worker = properties.worker();
    String instanceId = worker.instanceId();
    return new InflightActionWorker(
        redisson,
        service,
        queue,
        worker.consumerGroup(),
        instanceId == null || instanceId.isBlank() ? "worker-" + UUID.randomUUID() : instanceId,
        inflight.inflightWorkers(),
        worker.visibilityTimeout(),
        worker.pollTimeout(),
        worker.shutdownTimeout(),
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
