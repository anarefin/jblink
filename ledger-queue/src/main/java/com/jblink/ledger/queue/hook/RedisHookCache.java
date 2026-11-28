package com.jblink.ledger.queue.hook;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.HookCache;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link HookCache} in Redis (08 §2, 07 §3): one JSON list per (tenant, type) under {@link
 * RedisKeys#activeHooks}, for {@link #TTL}. A Redis failure degrades to a miss (the database is
 * read) and a failed eviction is logged: the stale entry then expires within the TTL.
 */
public class RedisHookCache implements HookCache {

  static final Duration TTL = Duration.ofMinutes(5);

  private static final Logger log = LoggerFactory.getLogger(RedisHookCache.class);
  private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {};

  private final RedissonClient redis;
  private final JsonMapper json = JsonMapper.builder().build();

  public RedisHookCache(RedissonClient redis) {
    this.redis = redis;
  }

  @Override
  public Optional<List<Hook>> get(String tenantId, HookType type) {
    try {
      String value = bucket(tenantId, type).get();
      return value == null ? Optional.empty() : Optional.of(decode(value));
    } catch (RuntimeException e) {
      log.warn("hook cache read failed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  @Override
  public void put(String tenantId, HookType type, List<Hook> hooks) {
    try {
      bucket(tenantId, type).set(encode(hooks), TTL);
    } catch (RuntimeException e) {
      log.warn("hook cache write failed: {}", e.getClass().getSimpleName());
    }
  }

  @Override
  public void evict(String tenantId) {
    try {
      for (HookType type : HookType.values()) {
        bucket(tenantId, type).delete();
      }
    } catch (RuntimeException e) {
      log.error(
          "hook cache eviction of tenant {} failed ({}): changes apply within {}",
          tenantId,
          e.getClass().getSimpleName(),
          TTL);
    }
  }

  private RBucket<String> bucket(String tenantId, HookType type) {
    return redis.getBucket(RedisKeys.activeHooks(tenantId, type.name()), StringCodec.INSTANCE);
  }

  private String encode(List<Hook> hooks) {
    List<Map<String, Object>> out = new ArrayList<>(hooks.size());
    for (Hook h : hooks) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("hook_id", h.hookId());
      m.put("name", h.name());
      m.put("url", h.url());
      m.put("type", h.type().name());
      m.put("active", h.active());
      m.put("timeout", h.timeout());
      m.put("retry_count", h.retryCount());
      m.put("created_at", h.createdAt().toString());
      m.put("last_run", h.lastRun() == null ? null : h.lastRun().toString());
      m.put("last_success", h.lastSuccess() == null ? null : h.lastSuccess().toString());
      out.add(m);
    }
    return json.writeValueAsString(out);
  }

  private List<Hook> decode(String value) {
    List<Hook> hooks = new ArrayList<>();
    for (Map<String, Object> m : json.readValue(value, LIST)) {
      hooks.add(
          new Hook(
              text(m, "hook_id"),
              text(m, "name"),
              text(m, "url"),
              HookType.valueOf(text(m, "type")),
              Boolean.TRUE.equals(m.get("active")),
              Integer.parseInt(text(m, "timeout")),
              Integer.parseInt(text(m, "retry_count")),
              Instant.parse(text(m, "created_at")),
              instant(m.get("last_run")),
              instant(m.get("last_success"))));
    }
    return hooks;
  }

  private static String text(Map<String, Object> m, String key) {
    Object v = m.get(key);
    if (v == null) {
      throw new IllegalStateException("hook cache entry without " + key);
    }
    return v.toString();
  }

  private static @Nullable Instant instant(@Nullable Object v) {
    return v == null ? null : Instant.parse(v.toString());
  }
}
