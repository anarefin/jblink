package com.jblink.ledger.app.config;

import jakarta.validation.constraints.AssertTrue;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Fails start-up with a binding validation error when no Redis address is configured (09 §1): one
 * of {@code spring.data.redis.url}, {@code .host} or {@code .cluster.nodes} must be set.
 */
@Validated
@ConfigurationProperties("spring.data.redis")
public record RedisRequirement(
    @Nullable String url, @Nullable String host, @Nullable Cluster cluster) {

  /** Cluster node list, as mapped from a multi-address {@code JBLINK_REDIS_DNS}. */
  public record Cluster(@Nullable List<String> nodes) {}

  @AssertTrue(
      message = "a Redis address is required (set SPRING_DATA_REDIS_URL or JBLINK_REDIS_DNS)")
  public boolean isAddressConfigured() {
    return hasText(url)
        || hasText(host)
        || (cluster != null && cluster.nodes() != null && !cluster.nodes().isEmpty());
  }

  private static boolean hasText(@Nullable String value) {
    return value != null && !value.isBlank();
  }
}
