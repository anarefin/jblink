package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ApiKeyService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.TenantStatus;
import com.jblink.ledger.service.model.VerifiedApiKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Authenticates an {@code X-Jblink-Key} API key (07 §4.3): a cache hit under its prefix is checked
 * against the key's SHA-256 digest in constant time; a miss goes to {@link ApiKeyService#verify}
 * (SECURITY DEFINER lookup + bcrypt) and caches the result. A suspended tenant's keys are refused
 * with {@code TENANT_SUSPENDED}, as its master key is: a miss reads the tenant's status, a hit the
 * cache's suspension marker. {@code last_used_at} is written on a virtual thread, at most once per
 * {@link #LAST_USED_INTERVAL} per key and instance.
 */
public final class ApiKeyAuthenticator implements AutoCloseable {

  static final Duration LAST_USED_INTERVAL = Duration.ofMinutes(1);

  private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthenticator.class);
  private static final int PREFIX_LENGTH = 16;

  private final ApiKeyService apiKeys;
  private final TenantService tenants;
  private final ApiKeyCache cache;
  private final Clock clock;
  private final Map<String, Instant> lastRecorded = new ConcurrentHashMap<>();
  private final ExecutorService recorder = Executors.newVirtualThreadPerTaskExecutor();

  public ApiKeyAuthenticator(
      ApiKeyService apiKeys, TenantService tenants, ApiKeyCache cache, Clock clock) {
    this.apiKeys = apiKeys;
    this.tenants = tenants;
    this.cache = cache;
    this.clock = clock;
  }

  /**
   * The verified key.
   *
   * @throws UnauthorizedException {@code AUTH_INVALID_API_KEY} or {@code AUTH_EXPIRED_API_KEY}
   */
  public VerifiedApiKey authenticate(String key) {
    String prefix = key.length() > PREFIX_LENGTH ? key.substring(0, PREFIX_LENGTH) : key;
    String digest = digest(key);
    VerifiedApiKey verified = fromCache(prefix, digest).orElse(null);
    if (verified == null) {
      verified = apiKeys.verify(key);
      requireActiveTenant(verified.tenantId());
      cache.putIfAbsent(prefix, new ApiKeyCache.Verified(verified, digest));
    } else {
      if (!clock.instant().isBefore(verified.expiresAt())) {
        throw new UnauthorizedException(ErrorCode.AUTH_EXPIRED_API_KEY, "API key is expired");
      }
      requireNotSuspended(verified.tenantId());
    }
    recordUse(verified);
    return verified;
  }

  /** Cache miss: the tenant's status from the database, as for the master key (07 §1). */
  private void requireActiveTenant(String tenantId) {
    TenantStatus status;
    try {
      status = tenants.get(tenantId).status();
    } catch (NotFoundException e) {
      throw new UnauthorizedException(ErrorCode.AUTH_INVALID_API_KEY, "invalid API key");
    }
    if (status != TenantStatus.ACTIVE) {
      throw suspended();
    }
  }

  /** Cache hit: the suspension marker, or the database when Redis cannot answer. */
  private void requireNotSuspended(String tenantId) {
    boolean suspended;
    try {
      suspended = cache.isTenantSuspended(tenantId);
    } catch (RuntimeException e) {
      requireActiveTenant(tenantId);
      return;
    }
    if (suspended) {
      throw suspended();
    }
  }

  private static ForbiddenException suspended() {
    return new ForbiddenException(ErrorCode.TENANT_SUSPENDED, "tenant is suspended");
  }

  private Optional<VerifiedApiKey> fromCache(String prefix, String digest) {
    Optional<ApiKeyCache.Entry> entry = cache.get(prefix);
    if (entry.isEmpty()) {
      return Optional.empty();
    }
    return switch (entry.get()) {
      case ApiKeyCache.Revoked r ->
          throw new UnauthorizedException(ErrorCode.AUTH_INVALID_API_KEY, "invalid API key");
      case ApiKeyCache.Verified v ->
          MessageDigest.isEqual(
                  v.keyDigest().getBytes(StandardCharsets.US_ASCII),
                  digest.getBytes(StandardCharsets.US_ASCII))
              ? Optional.of(v.key())
              : Optional.empty();
    };
  }

  private void recordUse(VerifiedApiKey key) {
    Instant now = clock.instant();
    Instant previous = lastRecorded.get(key.apiKeyId());
    if (previous != null && now.isBefore(previous.plus(LAST_USED_INTERVAL))) {
      return;
    }
    if (previous == null
        ? lastRecorded.putIfAbsent(key.apiKeyId(), now) != null
        : !lastRecorded.replace(key.apiKeyId(), previous, now)) {
      return;
    }
    try {
      recorder.execute(() -> {
        try {
          TenantContext.callAs(
              key.tenantId(),
              () -> {
                apiKeys.recordUse(key.apiKeyId());
                return null;
              });
        } catch (RuntimeException e) {
          log.warn(
              "could not record last use of {}: {}", key.apiKeyId(), e.getClass().getSimpleName());
        }
      });
    } catch (RejectedExecutionException e) {
      log.debug("shutting down: last use of {} not recorded", key.apiKeyId());
    }
  }

  private static String digest(String key) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    recorder.close();
  }
}
