package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.redisson.config.BaseMasterSlaveServersConfig;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.redis.*} (jledger 09, Q9): the Redisson connection pool, which the Redisson starter
 * does not take from {@code spring.data.redis.*}. Unset values keep Redisson's defaults.
 *
 * @param pool the connection pool; in Sentinel and cluster mode it sizes the primary's pool, which
 *     serves every read and write (ADR 0004)
 */
@ConfigurationProperties("ledger.redis")
public record RedisPoolProperties(@DefaultValue Pool pool) {

  /**
   * {@code ledger.redis.pool.*}.
   *
   * @param size most connections per Redis node ({@code JBLINK_REDIS_POOL_SIZE})
   * @param minIdle connections kept open while idle ({@code JBLINK_REDIS_MIN_IDLE_CONNS})
   * @param idleTimeout an idle connection above {@code minIdle} is closed after this; keep it below
   *     any server or proxy idle timeout ({@code JBLINK_REDIS_CONN_MAX_IDLE_TIME})
   */
  public record Pool(
      @Nullable Integer size, @Nullable Integer minIdle, @Nullable Duration idleTimeout) {

    public Pool {
      if (size != null && size < 1) {
        throw new IllegalArgumentException("ledger.redis.pool.size must be >= 1");
      }
      if (minIdle != null && (minIdle < 0 || (size != null && minIdle > size))) {
        throw new IllegalArgumentException(
            "ledger.redis.pool.min-idle must be between 0 and ledger.redis.pool.size");
      }
      if (idleTimeout != null && (idleTimeout.isNegative() || idleTimeout.isZero())) {
        throw new IllegalArgumentException("ledger.redis.pool.idle-timeout must be positive");
      }
    }
  }

  /** Applies the set values to the server configuration Redisson will use. */
  public void applyTo(Config config) {
    if (config.isSentinelConfig()) {
      applyTo(config.useSentinelServers());
    } else if (config.isClusterConfig()) {
      applyTo(config.useClusterServers());
    } else if (config.isSingleConfig()) {
      SingleServerConfig single = config.useSingleServer();
      if (pool.size() != null) {
        single.setConnectionPoolSize(pool.size());
      }
      if (pool.minIdle() != null) {
        single.setConnectionMinimumIdleSize(pool.minIdle());
      }
      if (pool.idleTimeout() != null) {
        single.setIdleConnectionTimeout(Math.toIntExact(pool.idleTimeout().toMillis()));
      }
    }
  }

  private void applyTo(BaseMasterSlaveServersConfig<?> servers) {
    if (pool.size() != null) {
      servers.setMasterConnectionPoolSize(pool.size());
    }
    if (pool.minIdle() != null) {
      servers.setMasterConnectionMinimumIdleSize(pool.minIdle());
    }
    if (pool.idleTimeout() != null) {
      servers.setIdleConnectionTimeout(Math.toIntExact(pool.idleTimeout().toMillis()));
    }
  }
}
