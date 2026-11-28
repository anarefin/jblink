package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.consumer.ClassifiedSiblingFailures;
import com.jblink.ledger.queue.consumer.FailureClassifier;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.LockContentionListener;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.consumer.TenantQueueSettings;
import com.jblink.ledger.queue.hotlane.HotLaneWorker;
import com.jblink.ledger.queue.hotlane.HotPairContention;
import com.jblink.ledger.queue.hotlane.HotPairRouter;
import com.jblink.ledger.queue.hotlane.HotPairs;
import com.jblink.ledger.queue.producer.QueueLaneRouter;
import com.jblink.ledger.service.QueuedPairService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.SiblingFailurePolicy;
import com.jblink.ledger.service.TenantService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Ticket 19's queue wiring (04 §3.5, §3.6):
 *
 * <ul>
 *   <li>the coalesced batch's {@link SiblingFailurePolicy}: ticket 15's first-try decision;
 *   <li>with {@code ledger.queue.hot-lane.enabled=true} (ruling 8): the pair state machine, the
 *       enqueue router, the lock-contention counter (replacing ticket 15's no-op listener) and, on
 *       workers, the hot lane's consumer. Off, none of them exists and every task goes to its
 *       partition (D-6).
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HotLaneProperties.class)
public class QueueHotLaneConfiguration {

  @Bean
  SiblingFailurePolicy queueSiblingFailurePolicy(
      TenantService tenants, QueueRetryProperties retry, Clock clock) {
    return new ClassifiedSiblingFailures(
        new FailureClassifier(retry.maxRetryAttempts(), retry.rejectLockContentionImmediately()),
        new TenantQueueSettings(
            tenants, retry.insufficientFundRetries(), retry.tenantSettingsTtl(), clock));
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.hot-lane.enabled", havingValue = "true")
  HotPairs hotPairs(RedissonClient redisson, HotLaneProperties properties) {
    return new HotPairs(redisson, properties);
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.hot-lane.enabled", havingValue = "true")
  QueueLaneRouter hotPairRouter(
      HotPairs pairs,
      QueuedPairService queued,
      HotLaneProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    return new HotPairRouter(
        pairs, queued, properties, meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @Primary
  @ConditionalOnProperty(name = "ledger.queue.hot-lane.enabled", havingValue = "true")
  LockContentionListener hotPairContention(
      HotPairs pairs, QueuedPairService queued, ObjectProvider<MeterRegistry> meters) {
    return new HotPairContention(
        pairs, queued, meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @ConditionalOnProperty(
      name = {"ledger.queue.hot-lane.enabled", "ledger.queue.worker.enabled"},
      havingValue = "true")
  HotLaneWorker hotLaneWorker(
      RedissonClient redisson,
      QueuedTransactionProcessor processor,
      FailurePolicy failures,
      QueueProperties queue,
      HotLaneProperties hotLane,
      PartitionWorker partitions,
      ObjectProvider<MeterRegistry> meters,
      ObjectProvider<ObservationRegistry> observations) {
    return new HotLaneWorker(
        redisson,
        processor,
        failures,
        queue,
        hotLane,
        partitions.instanceId(),
        meters.getIfAvailable(() -> Metrics.globalRegistry),
        observations.getIfAvailable(() -> ObservationRegistry.NOOP));
  }
}
