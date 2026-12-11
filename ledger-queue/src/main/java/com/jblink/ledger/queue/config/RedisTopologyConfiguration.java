package com.jblink.ledger.queue.config;

import org.redisson.config.Config;
import org.redisson.config.ReadMode;
import org.redisson.config.SubscriptionMode;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Sends every Redis read and subscription to the primary when Redis runs with replicas (ADR 0004).
 *
 * <p>Redisson's default in Sentinel and cluster mode is to read from replicas, which replicate
 * asynchronously and can lag. Leases, queue inspection, backpressure checks and caches must see
 * what was just written, so reads go to the primary. Replicas are there for failover, not for read
 * scaling. A single-server configuration is left as it is.
 */
@Configuration(proxyBeanMethods = false)
public class RedisTopologyConfiguration {

  @Bean
  RedissonAutoConfigurationCustomizer readFromThePrimary() {
    return RedisTopologyConfiguration::readFromPrimary;
  }

  static void readFromPrimary(Config config) {
    if (config.isSentinelConfig()) {
      config
          .useSentinelServers()
          .setReadMode(ReadMode.MASTER)
          .setSubscriptionMode(SubscriptionMode.MASTER);
    } else if (config.isClusterConfig()) {
      config
          .useClusterServers()
          .setReadMode(ReadMode.MASTER)
          .setSubscriptionMode(SubscriptionMode.MASTER);
    }
  }
}
