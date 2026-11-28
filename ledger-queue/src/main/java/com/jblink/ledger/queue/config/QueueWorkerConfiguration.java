package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.consumer.DeadLetterQueue;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.LockContentionListener;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.consumer.QueueInspector;
import com.jblink.ledger.queue.consumer.RetryRejectPolicy;
import com.jblink.ledger.queue.consumer.RetryStream;
import com.jblink.ledger.queue.consumer.TenantQueueSettings;
import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueueProperties;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.TenantService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.UUID;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The partition worker (ticket 14; 04 §3.3, §4), on when {@code ledger.queue.worker.enabled=true}
 * (the {@code worker} profile), and the queue view behind {@code /actuator/queues} on every
 * instance. The {@link FailurePolicy} is ticket 15's {@link RetryRejectPolicy} (04 §3.4, ADR 0002);
 * the {@link LockContentionListener} is a no-op until ticket 19's hot-pair counter replaces it.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(QueueRetryProperties.class)
public class QueueWorkerConfiguration {

  @Bean
  @ConditionalOnMissingBean
  LockContentionListener queueLockContentionListener() {
    return LockContentionListener.NONE;
  }

  @Bean
  @ConditionalOnMissingBean
  DeadLetterQueue queueDeadLetters(
      RedissonClient redisson, Clock clock, ObjectProvider<MeterRegistry> meters) {
    return new DeadLetterQueue(
        redisson, meters.getIfAvailable(() -> Metrics.globalRegistry), clock);
  }

  @Bean
  @ConditionalOnMissingBean
  FailurePolicy queueFailurePolicy(
      RedissonClient redisson,
      QueuedTransactionProcessor processor,
      QueuedTransactionRejecter rejecter,
      DeadLetterQueue deadLetters,
      @Qualifier("retryDelayQueue") DelayedQueue retryDelays,
      TenantService tenants,
      LockContentionListener contention,
      QueueRetryProperties retry,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new RetryRejectPolicy(
        redisson,
        processor,
        rejecter,
        deadLetters,
        retryDelays,
        new TenantQueueSettings(
            tenants, retry.insufficientFundRetries(), retry.tenantSettingsTtl(), clock),
        contention,
        retry,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  /** The retry delay ZSET (ADR 0002), on ticket 18's delay infrastructure with its own key. */
  @Bean
  DelayedQueue retryDelayQueue(RedissonClient redisson) {
    return new DelayedQueue(redisson, RetryStream.DELAYED);
  }

  /** Moves due retries to their partitions' retry streams; runs with the partition worker. */
  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  DelayedMover retryDelayMover(
      RedissonClient redisson,
      @Qualifier("retryDelayQueue") DelayedQueue retryDelayQueue,
      DelayedQueueProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new DelayedMover(
        redisson,
        retryDelayQueue,
        RetryStream.DELAYED_NAME,
        properties,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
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
