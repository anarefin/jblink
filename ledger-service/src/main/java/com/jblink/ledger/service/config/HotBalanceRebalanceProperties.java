package com.jblink.ledger.service.config;

import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.hot-balances.rebalance.*} (jledger 15, D-115.2): the shard rebalancer.
 *
 * @param enabled run the leader-elected rebalancer on worker instances
 * @param interval how often the rebalancer runs
 * @param skewThreshold a hot balance is levelled when its shard skew ({@code (max - min) / mean} of
 *     the shards' available amounts) is at least this
 * @param batchSize hot balances read per page while scanning a tenant
 */
@ConfigurationProperties("ledger.hot-balances.rebalance")
public record HotBalanceRebalanceProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("30s") Duration interval,
    @DefaultValue("0.5") BigDecimal skewThreshold,
    @DefaultValue("100") int batchSize) {

  public HotBalanceRebalanceProperties {
    if (interval.isNegative() || interval.isZero()) {
      throw new IllegalArgumentException("ledger.hot-balances.rebalance.interval must be positive");
    }
    if (skewThreshold.signum() <= 0) {
      throw new IllegalArgumentException(
          "ledger.hot-balances.rebalance.skew-threshold must be positive");
    }
    if (batchSize < 1) {
      throw new IllegalArgumentException("ledger.hot-balances.rebalance.batch-size must be >= 1");
    }
  }
}
