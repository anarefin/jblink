package com.jblink.ledger.queue.config;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.hook.HookDispatcher;
import com.jblink.ledger.queue.hook.HookWorker;
import com.jblink.ledger.queue.hook.RedisHookCache;
import com.jblink.ledger.queue.hook.RedisHookQueue;
import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueueProperties;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.HookTransport;
import com.jblink.ledger.service.TenantService;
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
 * Hooks (ticket 27; 08 §2): on every instance the active-hook cache, the call queue {@code
 * ledger:q:hook} and the {@code HOOK} outbox dispatcher; under {@code
 * ledger.queue.worker.enabled=true} the hook consumers and the mover of {@code
 * ledger:q:hook-delayed}. The HTTP side is the {@link HookTransport} bean of {@code
 * ledger-integration}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HookQueueProperties.class)
public class QueueHookConfiguration {

  /** The metric tag and lock suffix of {@code RedisKeys.Global.hookDelayed()}. */
  public static final String DELAYED_NAME = "hook-delayed";

  @Bean
  RedisHookCache hookCache(RedissonClient redisson) {
    return new RedisHookCache(redisson);
  }

  @Bean
  RedisHookQueue hookQueue(RedissonClient redisson) {
    return new RedisHookQueue(redisson);
  }

  @Bean
  HookDispatcher hookDispatcher(HookService hooks, RedisHookQueue hookQueue) {
    return new HookDispatcher(hooks, hookQueue);
  }

  @Bean
  DelayedQueue hookRetryQueue(RedissonClient redisson) {
    return new DelayedQueue(redisson, RedisKeys.Global.hookDelayed());
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  DelayedMover hookRetryMover(
      RedissonClient redisson,
      @Qualifier("hookRetryQueue") DelayedQueue hookRetryQueue,
      DelayedQueueProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new DelayedMover(
        redisson,
        hookRetryQueue,
        DELAYED_NAME,
        properties,
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  HookWorker hookWorker(
      RedissonClient redisson,
      HookService hooks,
      TenantService tenants,
      ObjectProvider<HookTransport> transports,
      @Qualifier("hookRetryQueue") DelayedQueue hookRetryQueue,
      HookQueueProperties hookProperties,
      QueueProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    QueueProperties.Worker worker = properties.worker();
    return new HookWorker(
        redisson,
        hooks,
        tenants,
        transports,
        hookRetryQueue,
        hookProperties,
        worker.consumerGroup(),
        worker.resolvedInstanceId(),
        hookProperties.visibilityTimeout(),
        worker.pollTimeout(),
        worker.shutdownTimeout(),
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
