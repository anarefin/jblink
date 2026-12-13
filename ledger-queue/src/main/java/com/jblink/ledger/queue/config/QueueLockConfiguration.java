package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.lock.RedisBalanceLocker;
import com.jblink.ledger.service.lock.BalanceLocker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The distributed balance lock (04 §2, ADR 0007): {@code lock_all} scripts on the application's
 * Redisson client.
 */
@Configuration(proxyBeanMethods = false)
public class QueueLockConfiguration {

  @Bean
  BalanceLocker balanceLocker(RedissonClient redisson, ObjectProvider<MeterRegistry> meters) {
    return new RedisBalanceLocker(redisson, meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
