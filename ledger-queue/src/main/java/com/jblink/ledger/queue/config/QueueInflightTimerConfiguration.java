package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.consumer.InflightTimerWorker;
import com.jblink.ledger.queue.producer.InflightTimerDispatcher;
import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueueProperties;
import com.jblink.ledger.queue.scheduler.RedisInflightTimerScheduler;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.model.InflightTimer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.UUID;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Inflight auto-void and auto-commit (ticket 21; 03 §7 IF-11, 04 §5): the {@code INFLIGHT_TIMER}
 * outbox dispatcher and the Redis scheduler on every instance; the {@code inflight-delayed} mover
 * and the {@code ledger:q:inflight-expiry} consumers under {@code ledger.queue.worker.enabled=true}
 * (the {@code worker} profile). The mover reuses {@code ledger.queue.delayed.*}, the consumers
 * {@code ledger.queue.inflight-workers} and the worker's visibility timeout.
 */
@Configuration(proxyBeanMethods = false)
public class QueueInflightTimerConfiguration {

  @Bean
  DelayedQueue inflightTimerQueue(RedissonClient redisson) {
    return new DelayedQueue(redisson, RedisInflightTimerScheduler.ZSET);
  }

  @Bean
  RedisInflightTimerScheduler inflightTimerScheduler(
      RedissonClient redisson,
      @Qualifier("inflightTimerQueue") DelayedQueue inflightTimerQueue,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new RedisInflightTimerScheduler(
        redisson,
        inflightTimerQueue,
        RedisInflightTimerScheduler.SCHEDULED,
        InflightTimer.STREAM,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  InflightTimerDispatcher inflightTimerDispatcher(RedisInflightTimerScheduler scheduler) {
    return new InflightTimerDispatcher(scheduler);
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  DelayedMover inflightTimerMover(
      RedissonClient redisson,
      @Qualifier("inflightTimerQueue") DelayedQueue inflightTimerQueue,
      DelayedQueueProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new DelayedMover(
        redisson,
        inflightTimerQueue,
        RedisInflightTimerScheduler.MOVER,
        properties,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  InflightTimerWorker inflightTimerWorker(
      RedissonClient redisson,
      InflightService service,
      QueueProperties properties,
      InflightQueueProperties inflight,
      ObjectProvider<MeterRegistry> meters) {
    QueueProperties.Worker worker = properties.worker();
    String instanceId = worker.instanceId();
    return new InflightTimerWorker(
        redisson,
        InflightTimer.STREAM,
        service,
        worker.consumerGroup(),
        instanceId == null || instanceId.isBlank() ? "worker-" + UUID.randomUUID() : instanceId,
        inflight.inflightWorkers(),
        worker.visibilityTimeout(),
        worker.pollTimeout(),
        worker.shutdownTimeout(),
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
