package com.jblink.ledger.queue.lock;

import com.jblink.ledger.service.AtomicBatchMarks;
import com.jblink.ledger.service.domain.BulkBatches;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * {@link AtomicBatchMarks} in Redis (03 §11 BK-4, BK-6): {@code SET NX} with the configured TTL,
 * under the tenant's key prefix (ruling 9), so a mark outlives the batch's queued items and expires
 * on its own. A tracked batch keeps its progress in a hash and its pending rows in a set; Lua
 * scripts update them, so registering an item and landing a row are each atomic. The scripts touch
 * several keys and so need a standalone or sentinel Redis, as the delayed queue does.
 */
public class RedisAtomicBatchMarks implements AtomicBatchMarks {

  /** KEYS: progress, pending. ARGV: ttl ms, tasks... */
  private static final String REGISTER =
      """
      if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
      if #ARGV > 1 then
        redis.call('SADD', KEYS[2], unpack(ARGV, 2))
        redis.call('PEXPIRE', KEYS[2], ARGV[1])
      end
      redis.call('HINCRBY', KEYS[1], 'queued', 1)
      return 1
      """;

  /** KEYS: progress, pending, failed, reported. ARGV: task or '', ttl ms, now. */
  private static final String LANDED =
      """
      if redis.call('EXISTS', KEYS[3]) == 1 then return -1 end
      local size = tonumber(redis.call('HGET', KEYS[1], 'size') or '0')
      if size == 0 then return -1 end
      if ARGV[1] ~= '' then redis.call('SREM', KEYS[2], ARGV[1]) end
      local queued = tonumber(redis.call('HGET', KEYS[1], 'queued') or '0')
      if queued < size then return -1 end
      if redis.call('SCARD', KEYS[2]) > 0 then return -1 end
      if redis.call('SET', KEYS[4], ARGV[3], 'NX', 'PX', ARGV[2]) then return size end
      return -1
      """;

  private final RedissonClient redisson;
  private final Duration ttl;
  private final Clock clock;

  public RedisAtomicBatchMarks(RedissonClient redisson, Duration ttl, Clock clock) {
    this.redisson = redisson;
    this.ttl = ttl;
    this.clock = clock;
  }

  @Override
  public void markFailed(String tenantId, String batchId) {
    setIfAbsent(BulkBatches.failedKey(tenantId, batchId));
  }

  @Override
  public boolean isFailed(String tenantId, String batchId) {
    return exists(BulkBatches.failedKey(tenantId, batchId));
  }

  @Override
  public boolean markRolledBack(String tenantId, String batchId) {
    return setIfAbsent(BulkBatches.rolledBackKey(tenantId, batchId));
  }

  @Override
  public boolean isRolledBack(String tenantId, String batchId) {
    return exists(BulkBatches.rolledBackKey(tenantId, batchId));
  }

  @Override
  public void track(String tenantId, String batchId, int size) {
    var progress =
        redisson.<String, String>getMap(
            BulkBatches.progressKey(tenantId, batchId), StringCodec.INSTANCE);
    progress.put("size", Integer.toString(size));
    progress.expire(ttl);
  }

  @Override
  public void register(String tenantId, String batchId, List<String> tasks) {
    List<Object> args = new ArrayList<>(tasks.size() + 1);
    args.add(Long.toString(ttl.toMillis()));
    args.addAll(tasks);
    redisson
        .getScript(StringCodec.INSTANCE)
        .eval(
            RScript.Mode.READ_WRITE,
            REGISTER,
            RScript.ReturnType.LONG,
            List.<Object>of(
                BulkBatches.progressKey(tenantId, batchId),
                BulkBatches.pendingKey(tenantId, batchId)),
            args.toArray());
  }

  @Override
  public OptionalInt landed(String tenantId, String batchId, @Nullable String task) {
    Long size =
        redisson
            .getScript(StringCodec.INSTANCE)
            .eval(
                RScript.Mode.READ_WRITE,
                LANDED,
                RScript.ReturnType.LONG,
                List.<Object>of(
                    BulkBatches.progressKey(tenantId, batchId),
                    BulkBatches.pendingKey(tenantId, batchId),
                    BulkBatches.failedKey(tenantId, batchId),
                    BulkBatches.reportedKey(tenantId, batchId)),
                task == null ? "" : task,
                Long.toString(ttl.toMillis()),
                clock.instant().toString());
    return size == null || size < 0 ? OptionalInt.empty() : OptionalInt.of(size.intValue());
  }

  private boolean setIfAbsent(String key) {
    return redisson
        .<String>getBucket(key, StringCodec.INSTANCE)
        .setIfAbsent(clock.instant().toString(), ttl);
  }

  private boolean exists(String key) {
    return redisson.getBucket(key, StringCodec.INSTANCE).isExists();
  }
}
