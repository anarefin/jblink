package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.monitor.MonitorEvalDispatcher;
import com.jblink.ledger.queue.monitor.RedisBalanceMonitorCache;
import com.jblink.ledger.service.BalanceMonitorService;
import com.jblink.ledger.service.BalanceService;
import org.redisson.api.RedissonClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Balance monitors (ticket 28; 08 §3): the {@code MONITOR_EVAL} outbox dispatcher, bounded at
 * {@code ledger.queue.monitor.concurrency} evaluations, and the Redis monitor cache. Both run on
 * every instance, like the relay.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MonitorQueueProperties.class)
public class QueueMonitorConfiguration {

  @Bean
  MonitorEvalDispatcher monitorEvalDispatcher(
      BalanceMonitorService monitors, BalanceService balances, MonitorQueueProperties properties) {
    return new MonitorEvalDispatcher(
        monitors, balances, properties.concurrency(), properties.acquireTimeout());
  }

  @Bean
  RedisBalanceMonitorCache balanceMonitorCache(RedissonClient redisson) {
    return new RedisBalanceMonitorCache(redisson);
  }
}
