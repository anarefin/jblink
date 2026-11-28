package com.jblink.ledger.queue.monitor;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.BalanceMonitorCache;
import com.jblink.ledger.service.model.BalanceMonitor;
import java.math.BigDecimal;
import java.math.BigInteger;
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
 * {@link BalanceMonitorCache} in Redis: one JSON string per balance under {@code
 * ledger:{tenant}:monitors:{balanceId}} (ruling 9) for {@link BalanceMonitorCache#TTL}. Entries
 * hold what evaluation needs (never {@code call_back_url}); amounts are decimal strings so they
 * survive the round trip exactly. A Redis failure is a miss on read and a warning on write.
 */
public class RedisBalanceMonitorCache implements BalanceMonitorCache {

  private static final Logger log = LoggerFactory.getLogger(RedisBalanceMonitorCache.class);
  private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {};

  private final RedissonClient redis;
  private final JsonMapper json = JsonMapper.builder().build();

  public RedisBalanceMonitorCache(RedissonClient redis) {
    this.redis = redis;
  }

  @Override
  public Optional<List<BalanceMonitor>> get(String tenantId, String balanceId) {
    try {
      String value = bucket(tenantId, balanceId).get();
      return value == null ? Optional.empty() : Optional.of(decode(value));
    } catch (RuntimeException e) {
      log.warn("monitor cache read failed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  @Override
  public void put(String tenantId, String balanceId, List<BalanceMonitor> monitors) {
    try {
      bucket(tenantId, balanceId).set(encode(monitors), TTL);
    } catch (RuntimeException e) {
      log.warn("monitor cache write failed: {}", e.getClass().getSimpleName());
    }
  }

  @Override
  public void evict(String tenantId, String balanceId) {
    try {
      bucket(tenantId, balanceId).delete();
    } catch (RuntimeException e) {
      log.error(
          "monitor cache eviction failed ({}): a changed monitor may be evaluated as it was for up"
              + " to {}",
          e.getClass().getSimpleName(),
          TTL);
    }
  }

  private RBucket<String> bucket(String tenantId, String balanceId) {
    return redis.getBucket(RedisKeys.monitors(tenantId, balanceId), StringCodec.INSTANCE);
  }

  private String encode(List<BalanceMonitor> monitors) {
    List<Map<String, Object>> entries = new ArrayList<>();
    for (BalanceMonitor m : monitors) {
      Map<String, Object> e = new LinkedHashMap<>();
      e.put("monitor_id", m.monitorId());
      e.put("balance_id", m.balanceId());
      e.put("description", m.description());
      e.put("created_at", m.createdAt().toString());
      e.put("field", m.condition().field());
      e.put("operator", m.condition().operator());
      e.put("value", m.condition().value().toPlainString());
      e.put("precision", m.condition().precision());
      e.put("precise_value", m.condition().preciseValue().toString());
      e.put("trigger", m.trigger());
      e.put("condition_state", m.conditionState());
      entries.add(e);
    }
    return json.writeValueAsString(entries);
  }

  private List<BalanceMonitor> decode(String value) {
    List<BalanceMonitor> monitors = new ArrayList<>();
    for (Map<String, Object> e : json.readValue(value, LIST)) {
      monitors.add(
          new BalanceMonitor(
              text(e, "monitor_id"),
              text(e, "balance_id"),
              optional(e, "description"),
              Instant.parse(text(e, "created_at")),
              new BalanceMonitor.Condition(
                  text(e, "field"),
                  text(e, "operator"),
                  new BigDecimal(text(e, "value")),
                  Long.parseLong(text(e, "precision")),
                  new BigInteger(text(e, "precise_value"))),
              text(e, "trigger"),
              e.get("condition_state") instanceof Boolean b ? b : null));
    }
    return monitors;
  }

  private static String text(Map<String, Object> e, String key) {
    Object v = e.get(key);
    if (v == null) {
      throw new IllegalStateException("monitor cache entry without " + key);
    }
    return v.toString();
  }

  private static @Nullable String optional(Map<String, Object> e, String key) {
    Object v = e.get(key);
    return v == null ? null : v.toString();
  }
}
