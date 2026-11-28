package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueueProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Scheduled transactions (ticket 18; 04 §5; ADR 0001): the {@code ledger:q:delayed} ZSET, written
 * by the ENQUEUE dispatcher on every instance, and its leader-elected mover, which runs with the
 * partition worker ({@code ledger.queue.worker.enabled=true}, the {@code worker} profile).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DelayedQueueProperties.class)
public class QueueDelayedConfiguration {

  /** The metric tag and lock suffix of {@link DelayedQueue#KEY}. */
  public static final String SCHEDULED_NAME = "delayed";

  @Bean
  DelayedQueue scheduledTransactionQueue(RedissonClient redisson) {
    return new DelayedQueue(redisson, DelayedQueue.KEY);
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  DelayedMover scheduledTransactionMover(
      RedissonClient redisson,
      DelayedQueue scheduledTransactionQueue,
      DelayedQueueProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new DelayedMover(
        redisson,
        scheduledTransactionQueue,
        SCHEDULED_NAME,
        properties,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
