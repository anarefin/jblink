package com.jblink.ledger.queue.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.redisson.config.ClusterServersConfig;
import org.redisson.config.Config;
import org.redisson.config.ReadMode;
import org.redisson.config.SentinelServersConfig;
import org.redisson.config.SubscriptionMode;

/** ADR 0004: with replicas, reads and subscriptions go to the primary. */
class RedisTopologyConfigurationTest {

  @Test
  void sentinelModeReadsAndSubscribesOnThePrimary() {
    Config config = new Config();
    config
        .useSentinelServers()
        .setMasterName("jblink-redis")
        .addSentinelAddress("redis://s1:26379");

    RedisTopologyConfiguration.readFromPrimary(config);

    SentinelServersConfig sentinel = config.useSentinelServers();
    assertThat(sentinel.getReadMode()).isEqualTo(ReadMode.MASTER);
    assertThat(sentinel.getSubscriptionMode()).isEqualTo(SubscriptionMode.MASTER);
  }

  @Test
  void clusterModeReadsAndSubscribesOnThePrimary() {
    Config config = new Config();
    config.useClusterServers().addNodeAddress("redis://r1:6379");

    RedisTopologyConfiguration.readFromPrimary(config);

    ClusterServersConfig cluster = config.useClusterServers();
    assertThat(cluster.getReadMode()).isEqualTo(ReadMode.MASTER);
    assertThat(cluster.getSubscriptionMode()).isEqualTo(SubscriptionMode.MASTER);
  }

  @Test
  void singleServerModeIsLeftAsItIs() {
    Config config = new Config();
    config.useSingleServer().setAddress("redis://r:6379");

    RedisTopologyConfiguration.readFromPrimary(config);

    assertThat(config.isSentinelConfig()).isFalse();
    assertThat(config.isClusterConfig()).isFalse();
  }
}
