package com.jblink.ledger.security.service;

import com.jblink.ledger.security.config.RateLimitProperties;
import io.github.bucket4j.BandwidthBuilder;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.EstimationProbe;
import io.github.bucket4j.TokensInheritanceStrategy;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.redisson.Bucket4jRedisson;
import java.time.Duration;
import java.util.Optional;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

/**
 * Bucket4j buckets in Redis through Redisson (07 §6), shared by every instance. A bucket is kept
 * for {@link RateLimitProperties#bucketExpiry()} after its last use. A changed limit (a tenant's
 * new settings) replaces the stored configuration on the next request.
 */
@Component
public class RedisRequestRateLimiter implements RequestRateLimiter {

  private static final long NANOS_PER_SECOND = 1_000_000_000L;

  private final ProxyManager<String> buckets;

  public RedisRequestRateLimiter(RedissonClient redis, RateLimitProperties properties) {
    this.buckets =
        Bucket4jRedisson.casBasedBuilder(((Redisson) redis).getCommandExecutor())
            .expirationAfterWrite(
                ExpirationAfterWriteStrategy.fixedTimeToLive(properties.bucketExpiry()))
            .build();
  }

  @Override
  public Optional<Duration> tryAcquire(String key, RateLimit limit) {
    ConsumptionProbe probe = bucket(key, limit).tryConsumeAndReturnRemaining(1);
    return probe.isConsumed()
        ? Optional.empty()
        : Optional.of(Duration.ofNanos(probe.getNanosToWaitForRefill()));
  }

  @Override
  public Optional<Duration> peek(String key, RateLimit limit) {
    EstimationProbe probe = bucket(key, limit).estimateAbilityToConsume(1);
    return probe.canBeConsumed()
        ? Optional.empty()
        : Optional.of(Duration.ofNanos(probe.getNanosToWaitForRefill()));
  }

  @Override
  public void refund(String key, RateLimit limit) {
    bucket(key, limit).addTokens(1);
  }

  private BucketProxy bucket(String key, RateLimit limit) {
    return buckets
        .builder()
        .withImplicitConfigurationReplacement(version(limit), TokensInheritanceStrategy.RESET)
        .build(key, () -> configuration(limit));
  }

  /** {@code burst} tokens, one more every {@code 1/rps} seconds. */
  static BucketConfiguration configuration(RateLimit limit) {
    long nanosPerToken = Math.max(1, Math.round(NANOS_PER_SECOND / limit.rps()));
    return BucketConfiguration.builder()
        .addLimit(
            BandwidthBuilder.builder()
                .capacity(limit.burst())
                .refillGreedy(1, Duration.ofNanos(nanosPerToken))
                .build())
        .build();
  }

  /** A non-negative version per distinct limit, so a changed limit replaces the old one. */
  private static long version(RateLimit limit) {
    return Integer.toUnsignedLong(limit.hashCode());
  }
}
