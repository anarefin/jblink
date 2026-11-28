package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.service.RecoveryRunLog;
import com.jblink.ledger.service.model.RecoveryRun;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The last recovery run (04 §6), kept as JSON in {@value #KEY} so {@code /actuator/queues} shows it
 * on every instance (09 §2). Counts, times and the tenant id only.
 */
public class RedisRecoveryRunLog implements RecoveryRunLog {

  /** Ruling 9: a global key, no tenant. */
  public static final String KEY = "ledger:recovery:last-run";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final RedissonClient redisson;

  public RedisRecoveryRunLog(RedissonClient redisson) {
    this.redisson = redisson;
  }

  @Override
  public void record(RecoveryRun run) {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("trigger", run.trigger());
    if (run.tenantId() != null) {
      json.put("tenant_id", run.tenantId());
    }
    json.put("threshold_ms", run.threshold().toMillis());
    json.put("started_at", run.startedAt().toString());
    json.put("finished_at", run.finishedAt().toString());
    json.put("examined", run.examined());
    json.put("recovered", run.recovered());
    json.put("rejected", run.rejected());
    json.put("failed", run.failed());
    bucket().set(JSON.writeValueAsString(json));
  }

  @Override
  public Optional<RecoveryRun> last() {
    String raw = bucket().get();
    if (raw == null) {
      return Optional.empty();
    }
    Map<String, Object> json = JSON.readValue(raw, MAP);
    Object tenant = json.get("tenant_id");
    return Optional.of(
        new RecoveryRun(
            String.valueOf(json.get("trigger")),
            tenant == null ? null : tenant.toString(),
            Duration.ofMillis(number(json, "threshold_ms")),
            Instant.parse(String.valueOf(json.get("started_at"))),
            Instant.parse(String.valueOf(json.get("finished_at"))),
            (int) number(json, "examined"),
            (int) number(json, "recovered"),
            (int) number(json, "rejected"),
            (int) number(json, "failed")));
  }

  private static long number(Map<String, Object> json, String key) {
    return json.get(key) instanceof Number n ? n.longValue() : 0;
  }

  private RBucket<String> bucket() {
    return redisson.getBucket(KEY, StringCodec.INSTANCE);
  }
}
