package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.model.IndexTask;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.time.Duration;
import org.redisson.api.RBucket;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;

/**
 * Delivers {@code INDEX} outbox events (08 §4, 04 §8, D-2): {@code XADD} of the {@link IndexTask}
 * to {@code ledger:q:index}. A refresh is added only if no refresh of the same tenant, collection
 * and id is already queued ({@code ledger:{tenant}:index:refresh:{collection}:{id}}); the indexer
 * clears that mark before it re-reads the row, so an update committed after the read queues a new
 * refresh. With search disabled the event completes without doing anything.
 */
public class IndexDispatcher implements OutboxDispatcher {

  public static final String STREAM = "ledger:q:index";

  private final RedissonClient redisson;
  private final boolean enabled;
  private final Duration refreshDedupTtl;

  public IndexDispatcher(RedissonClient redisson, boolean enabled, Duration refreshDedupTtl) {
    this.redisson = redisson;
    this.enabled = enabled;
    this.refreshDedupTtl = refreshDedupTtl;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.INDEX;
  }

  @Override
  public void dispatch(OutboxEvent event) {
    if (!enabled) {
      return;
    }
    IndexTask task = IndexTask.fromFields(event.tenantId(), event.payload());
    RBucket<String> mark = null;
    if (task.mode() == IndexTask.Mode.REFRESH) {
      mark =
          redisson.getBucket(
              RedisKeys.searchIndexRefresh(task.tenantId(), task.collection(), task.documentId()),
              StringCodec.INSTANCE);
      if (!mark.setIfAbsent("1", refreshDedupTtl)) {
        return;
      }
    }
    RStream<String, String> stream = redisson.getStream(STREAM, StringCodec.INSTANCE);
    try {
      stream.add(StreamAddArgs.entries(task.toFields()));
    } catch (RuntimeException e) {
      if (mark != null) {
        mark.delete();
      }
      throw e;
    }
  }
}
