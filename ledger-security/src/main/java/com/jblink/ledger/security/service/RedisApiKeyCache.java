package com.jblink.ledger.security.service;

import com.jblink.ledger.service.model.ApiKeyRevoked;
import com.jblink.ledger.service.model.VerifiedApiKey;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ApiKeyCache} in Redis (07 §4.3): one string per key under {@value #KEY_PREFIX}{@code
 * <prefix>} (a global key, ruling 9: it is read before the tenant is known), for {@link #TTL}. The
 * entry holds the key's identity, scopes, expiry and a SHA-256 digest of the key; never the
 * plaintext or the bcrypt hash. A Redis failure degrades to a cache miss.
 */
@Component
public class RedisApiKeyCache implements ApiKeyCache {

  static final String KEY_PREFIX = "ledger:apikey:";
  static final Duration TTL = Duration.ofMinutes(5);

  private static final Logger log = LoggerFactory.getLogger(RedisApiKeyCache.class);
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  private static final String REVOKED = "{\"revoked\":true}";

  private final RedissonClient redis;
  private final JsonMapper json = JsonMapper.builder().build();

  public RedisApiKeyCache(RedissonClient redis) {
    this.redis = redis;
  }

  @Override
  public Optional<Entry> get(String prefix) {
    try {
      String value = bucket(prefix).get();
      return value == null ? Optional.empty() : Optional.of(decode(value));
    } catch (RuntimeException e) {
      log.warn("API key cache read failed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  @Override
  public void putIfAbsent(String prefix, Verified entry) {
    try {
      bucket(prefix).setIfAbsent(encode(entry), TTL);
    } catch (RuntimeException e) {
      log.warn("API key cache write failed: {}", e.getClass().getSimpleName());
    }
  }

  @Override
  public void markRevoked(String prefix) {
    try {
      bucket(prefix).set(REVOKED, TTL);
    } catch (RuntimeException e) {
      log.error(
          "API key cache eviction failed ({}): a revoked key may authenticate for up to {}",
          e.getClass().getSimpleName(),
          TTL);
    }
  }

  /** Drops the key once the revoking transaction has committed. */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onRevoked(ApiKeyRevoked event) {
    markRevoked(event.keyPrefix());
  }

  private RBucket<String> bucket(String prefix) {
    return redis.getBucket(KEY_PREFIX + prefix, StringCodec.INSTANCE);
  }

  private String encode(Verified entry) {
    VerifiedApiKey k = entry.key();
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("api_key_id", k.apiKeyId());
    m.put("tenant_id", k.tenantId());
    m.put("owner_id", k.ownerId());
    m.put("scopes", k.scopes());
    m.put("expires_at", k.expiresAt().toEpochMilli());
    m.put("key_prefix", k.keyPrefix());
    m.put("key_digest", entry.keyDigest());
    return json.writeValueAsString(m);
  }

  private Entry decode(String value) {
    Map<String, Object> m = json.readValue(value, MAP);
    if (Boolean.TRUE.equals(m.get("revoked"))) {
      return new Revoked();
    }
    List<String> scopes =
        ((List<?>) m.getOrDefault("scopes", List.of())).stream().map(String::valueOf).toList();
    return new Verified(
        new VerifiedApiKey(
            field(m, "api_key_id"),
            field(m, "tenant_id"),
            field(m, "owner_id"),
            scopes,
            Instant.ofEpochMilli(Long.parseLong(field(m, "expires_at"))),
            field(m, "key_prefix")),
        field(m, "key_digest"));
  }

  private static String field(Map<String, Object> m, String name) {
    Object value = m.get(name);
    if (value == null) {
      throw new IllegalStateException("API key cache entry without " + name);
    }
    return String.valueOf(value);
  }
}
