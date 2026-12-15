package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.consumer.ClassifiedSiblingFailures;
import com.jblink.ledger.queue.consumer.FailureClassifier;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.queue.consumer.LockContentionListener;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.hotlane.HotLaneWorker;
import com.jblink.ledger.queue.hotlane.HotPairContention;
import com.jblink.ledger.queue.hotlane.HotPairRouter;
import com.jblink.ledger.queue.hotlane.HotPairs;
import com.jblink.ledger.service.QueuedPairService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.SiblingFailurePolicy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.observation.ObservationRegistry;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 *       accept-time lane resolver and dispatch-time router ({@link HotPairRouter}, both), the
 *       lock-contention counter (replacing ticket 15's no-op listener) and, on workers, the hot
 *       lane's consumer. Off, none of them exists: every transaction is saved on the normal lane
 *       and every task goes to its partition, even one saved {@code hot} before (D-6).
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HotLaneProperties.class)
public class QueueHotLaneConfiguration {

  private static final Logger log = LoggerFactory.getLogger(QueueHotLaneConfiguration.class);

  @Bean
  SiblingFailurePolicy queueSiblingFailurePolicy(QueueRetryProperties retry) {
    return new ClassifiedSiblingFailures(
        new FailureClassifier(retry.maxRetryAttempts(), retry.rejectLockContentionImmediately()),
        retry.insufficientFundRetries());
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.hot-lane.enabled", havingValue = "true")
  HotPairs hotPairs(RedissonClient redisson, HotLaneProperties properties) {
    return new HotPairs(redisson, properties);
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.hot-lane.enabled", havingValue = "true")
  HotPairRouter hotPairRouter(
      HotPairs pairs,
      QueuedPairService queued,
      HotLaneProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    log.warn(
        "the hot lane is enabled (ledger.queue.hot-lane.enabled): queued transactions of one source"
            + " are no longer applied strictly in acceptance order; see ADR 0008");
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
