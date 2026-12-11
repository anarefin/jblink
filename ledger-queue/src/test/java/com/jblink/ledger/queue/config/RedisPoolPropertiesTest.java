package com.jblink.ledger.queue.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.redisson.config.ClusterServersConfig;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;

/** Jledger 09 (Q9): {@code ledger.redis.pool.*} sizes Redisson's connection pool. */
class RedisPoolPropertiesTest {

  @Test
  void sizesASingleServerPool() {
    Config config = new Config();
    config.useSingleServer().setAddress("redis://r:6379");

    new RedisPoolProperties(new RedisPoolProperties.Pool(128, 16, Duration.ofMinutes(2)))
        .applyTo(config);

    SingleServerConfig single = config.useSingleServer();
    assertThat(single.getConnectionPoolSize()).isEqualTo(128);
    assertThat(single.getConnectionMinimumIdleSize()).isEqualTo(16);
    assertThat(single.getIdleConnectionTimeout()).isEqualTo(120_000);
  }

  @Test
  void sizesThePrimaryPoolOfACluster() {
    Config config = new Config();
    config.useClusterServers().addNodeAddress("redis://r1:6379");

    new RedisPoolProperties(new RedisPoolProperties.Pool(96, 8, null)).applyTo(config);

    ClusterServersConfig cluster = config.useClusterServers();
    assertThat(cluster.getMasterConnectionPoolSize()).isEqualTo(96);
    assertThat(cluster.getMasterConnectionMinimumIdleSize()).isEqualTo(8);
  }

  @Test
  void unsetValuesKeepRedissonsDefaults() {
    Config config = new Config();
    config.useSingleServer().setAddress("redis://r:6379");
    int defaultPool = config.useSingleServer().getConnectionPoolSize();

    new RedisPoolProperties(new RedisPoolProperties.Pool(null, null, null)).applyTo(config);

    assertThat(config.useSingleServer().getConnectionPoolSize()).isEqualTo(defaultPool);
  }

  @Test
  void minIdleAbovePoolSizeIsRefused() {
    assertThatThrownBy(() -> new RedisPoolProperties.Pool(4, 8, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("ledger.redis.pool.min-idle");
  }
}
