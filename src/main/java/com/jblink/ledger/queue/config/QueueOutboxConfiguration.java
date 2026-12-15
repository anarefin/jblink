package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.outbox.OutboxRelayRunner;
import com.jblink.ledger.queue.producer.QueueLaneRouter;
import com.jblink.ledger.queue.producer.TransactionEnqueueDispatcher;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.outbox.OutboxRelay;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The Redis side of the outbox (ticket 13): the {@code ENQUEUE} dispatcher onto the partition
 * streams, and the relay runner, which {@code ledger.outbox.relay-enabled=false} turns off.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(QueueProperties.class)
public class QueueOutboxConfiguration {

  @Bean
  TransactionEnqueueDispatcher transactionEnqueueDispatcher(
      RedissonClient redisson,
      QueueProperties queue,
      ObjectProvider<MeterRegistry> meters,
      DelayedQueue scheduledTransactionQueue,
      ObjectProvider<QueueLaneRouter> lanes) {
    return new TransactionEnqueueDispatcher(
        redisson,
        queue.numberOfQueues(),
        meters.getIfAvailable(() -> Metrics.globalRegistry),
        scheduledTransactionQueue,
        lanes.getIfAvailable(() -> QueueLaneRouter.PARTITIONS));
  }

  @Bean
  @ConditionalOnProperty(
      name = "ledger.outbox.relay-enabled",
      havingValue = "true",
      matchIfMissing = true)
  OutboxRelayRunner outboxRelayRunner(OutboxRelay relay, OutboxProperties properties) {
    return new OutboxRelayRunner(relay, properties);
  }
}
