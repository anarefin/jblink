package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.LeaveUnacknowledged;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.consumer.QueueInspector;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.UUID;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The partition worker (ticket 14; 04 §3.3, §4), on when {@code ledger.queue.worker.enabled=true}
 * (the {@code worker} profile), and the queue view behind {@code /actuator/queues} on every
 * instance. Ticket 15 replaces the {@link FailurePolicy} bean.
 */
@Configuration(proxyBeanMethods = false)
public class QueueWorkerConfiguration {

  @Bean
  @ConditionalOnMissingBean
  FailurePolicy queueFailurePolicy() {
    return new LeaveUnacknowledged();
  }

  @Bean
  QueueInspector queueInspector(RedissonClient redisson, QueueProperties queue) {
    return new QueueInspector(redisson, queue.numberOfQueues(), queue.worker().consumerGroup());
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  PartitionWorker partitionWorker(
      RedissonClient redisson,
      QueuedTransactionProcessor processor,
      FailurePolicy failures,
      QueueProperties queue,
      Clock clock,
      ObjectProvider<MeterRegistry> meters,
      ObjectProvider<ObservationRegistry> observations) {
    String instanceId = queue.worker().instanceId();
    return new PartitionWorker(
        redisson,
        processor,
        failures,
        queue,
        instanceId == null || instanceId.isBlank() ? "worker-" + UUID.randomUUID() : instanceId,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry),
        observations.getIfAvailable(() -> ObservationRegistry.NOOP));
  }
}
