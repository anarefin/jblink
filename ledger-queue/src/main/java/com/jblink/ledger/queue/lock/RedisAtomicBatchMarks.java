package com.jblink.ledger.queue.lock;

import com.jblink.ledger.service.AtomicBatchMarks;
import com.jblink.ledger.service.domain.BulkBatches;
import java.time.Duration;
import java.time.Instant;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * {@link AtomicBatchMarks} in Redis (03 §11 BK-4): {@code SET NX} with the configured TTL, under
 * the tenant's key prefix (ruling 9), so a mark outlives the batch's queued items and expires on
 * its own.
 */
public class RedisAtomicBatchMarks implements AtomicBatchMarks {

  private final RedissonClient redisson;
  private final Duration ttl;

  public RedisAtomicBatchMarks(RedissonClient redisson, Duration ttl) {
    this.redisson = redisson;
    this.ttl = ttl;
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

  private boolean setIfAbsent(String key) {
    return redisson
        .<String>getBucket(key, StringCodec.INSTANCE)
        .setIfAbsent(Instant.now().toString(), ttl);
  }

  private boolean exists(String key) {
    return redisson.getBucket(key, StringCodec.INSTANCE).isExists();
  }
}
