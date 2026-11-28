package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.model.ReindexProgress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reindex progress and the running marker in Redis (08 §4), per scope: {@code
 * ledger:{tenant}:reindex:*} for a tenant, {@code ledger:reindex:all:*} for the platform admin's
 * all-tenants job (07 §3, ruling 9). Claiming the marker and writing the first progress is one Lua
 * script, so of two concurrent starts exactly one wins and the other reads the winner's progress.
 */
final class ReindexStore {

  /** KEYS: running, progress. ARGV: job id, ttl ms, progress. {1} claimed, {0, progress} not. */
  private static final String CLAIM =
      """
      if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
        redis.call('SET', KEYS[2], ARGV[3])
        return {1}
      end
      return {0, redis.call('GET', KEYS[2]) or ''}
      """;

  /** KEYS: running. ARGV: job id. Releases the marker only if this job still holds it. */
  private static final String RELEASE =
      """
      if redis.call('GET', KEYS[1]) == ARGV[1] then
        return redis.call('DEL', KEYS[1])
      end
      return 0
      """;

  private static final JsonMapper JSON =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

  private final RedissonClient redisson;

  ReindexStore(RedissonClient redisson) {
    this.redisson = redisson;
  }

  /** A reindex scope: one tenant, or every tenant ({@code null}). */
  record Scope(@Nullable String tenantId) {

    String running() {
      return tenantId == null
          ? RedisKeys.Global.reindexAllRunning()
          : RedisKeys.reindexRunning(tenantId);
    }

    String progress() {
      return tenantId == null
          ? RedisKeys.Global.reindexAllProgress()
          : RedisKeys.reindexProgress(tenantId);
    }

    @Override
    public String toString() {
      return tenantId == null ? "all tenants" : "tenant " + tenantId;
    }
  }

  /** Empty when claimed; otherwise the running job's progress. */
  Optional<ReindexProgress> claim(Scope scope, String jobId, Duration ttl, ReindexProgress first) {
    List<Object> result =
        redisson
            .getScript(StringCodec.INSTANCE)
            .eval(
                RScript.Mode.READ_WRITE,
                CLAIM,
                RScript.ReturnType.LIST,
                List.of(scope.running(), scope.progress()),
                jobId,
                Long.toString(ttl.toMillis()),
                JSON.writeValueAsString(first));
    if (result != null && !result.isEmpty() && "1".equals(String.valueOf(result.getFirst()))) {
      return Optional.empty();
    }
    String current = result != null && result.size() > 1 ? String.valueOf(result.get(1)) : "";
    // The marker exists, so a job runs even if its first progress write is not visible yet.
    return Optional.of(current.isEmpty() ? first : JSON.readValue(current, ReindexProgress.class));
  }

  void save(Scope scope, ReindexProgress progress) {
    redisson
        .<String>getBucket(scope.progress(), StringCodec.INSTANCE)
        .set(JSON.writeValueAsString(progress));
  }

  void release(Scope scope, String jobId) {
    redisson
        .getScript(StringCodec.INSTANCE)
        .eval(
            RScript.Mode.READ_WRITE,
            RELEASE,
            RScript.ReturnType.LONG,
            List.of(scope.running()),
            jobId);
  }

  /**
   * The scope's latest progress. A job shown running whose marker has expired died with its
   * instance; it is reported as failed.
   */
  Optional<ReindexProgress> progress(Scope scope, Instant now) {
    String json = redisson.<String>getBucket(scope.progress(), StringCodec.INSTANCE).get();
    if (json == null) {
      return Optional.empty();
    }
    ReindexProgress p = JSON.readValue(json, ReindexProgress.class);
    if (p.running() && !redisson.getBucket(scope.running(), StringCodec.INSTANCE).isExists()) {
      List<String> errors = new java.util.ArrayList<>(p.errors());
      errors.add("the reindex stopped without finishing (its instance went away)");
      p =
          new ReindexProgress(
              ReindexProgress.FAILED,
              p.phase(),
              p.totalRecords(),
              p.processedRecords(),
              errors,
              p.startedAt(),
              now,
              false,
              null,
              null,
              p.batchSize());
    }
    return Optional.of(p);
  }
}
