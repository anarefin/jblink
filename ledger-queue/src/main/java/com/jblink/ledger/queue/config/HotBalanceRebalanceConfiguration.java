package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.scheduler.LeaderElectedJob;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.service.config.HotBalanceRebalanceProperties;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Jledger 15 (D-115.2): the shard rebalancer, a {@link LeaderElectedJob} ({@code
 * ledger:lock:job:shard-rebalancer}) on worker instances ({@code worker} profile) while {@code
 * ledger.hot-balances.rebalance.enabled}; every {@code interval}, one instance levels every
 * tenant's skewed hot balances.
 */
@Configuration(proxyBeanMethods = false)
public class HotBalanceRebalanceConfiguration {

  public static final String JOB_NAME = "shard-rebalancer";

  static final String WORKER_AND_REBALANCE =
      "${ledger.queue.worker.enabled:false} and ${ledger.hot-balances.rebalance.enabled:true}";

  @Bean
  @ConditionalOnExpression(WORKER_AND_REBALANCE)
  LeaderElectedJob shardRebalancerJob(
      RedissonClient redisson,
      HotBalanceService hotBalances,
      HotBalanceRebalanceProperties properties) {
    return new LeaderElectedJob(
        redisson, JOB_NAME, properties.interval(), hotBalances::rebalanceAllTenants);
  }
}
