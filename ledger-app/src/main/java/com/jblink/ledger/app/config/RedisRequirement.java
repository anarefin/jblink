package com.jblink.ledger.app.config;

import jakarta.validation.constraints.AssertTrue;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Fails start-up with a binding validation error when no Redis address is configured (09 §1): one
 * of {@code spring.data.redis.url}, {@code .host}, {@code .cluster.nodes} or a Sentinel {@code
 * .sentinel.master} with {@code .sentinel.nodes} (ADR 0004) must be set.
 */
@Validated
@ConfigurationProperties("spring.data.redis")
public record RedisRequirement(
    @Nullable String url,
    @Nullable String host,
    @Nullable Cluster cluster,
    @Nullable Sentinel sentinel) {

  /** Cluster node list, as mapped from a multi-address {@code JBLINK_REDIS_DNS}. */
  public record Cluster(@Nullable List<String> nodes) {}

  /** Sentinel failover (ADR 0004): the monitored master's name and the Sentinel addresses. */
  public record Sentinel(@Nullable String master, @Nullable List<String> nodes) {}

  @AssertTrue(
      message =
          "a Redis address is required (set SPRING_DATA_REDIS_URL, JBLINK_REDIS_DNS, or"
              + " SPRING_DATA_REDIS_SENTINEL_MASTER with SPRING_DATA_REDIS_SENTINEL_NODES)")
  public boolean isAddressConfigured() {
    return hasText(url)
        || hasText(host)
        || (cluster != null && hasEntries(cluster.nodes()))
        || (sentinel != null && hasText(sentinel.master()) && hasEntries(sentinel.nodes()));
  }

  private static boolean hasText(@Nullable String value) {
    return value != null && !value.isBlank();
  }

  private static boolean hasEntries(@Nullable List<String> values) {
    return values != null && !values.isEmpty();
  }
}
