package com.jblink.ledger.queue.producer;

import com.jblink.ledger.service.InflightActionQueue;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.InflightActionTask;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * {@link InflightActionQueue} on Redis (03 §7 IF-7, 04 §3.1; ADR 0001): one Lua script sets the
 * pending marker {@code ledger:{tenant}:inflight-action:{txnId}} with {@code SET NX} and, only if
 * it was free, adds the task to {@code ledger:q:inflight-commit}. That is Jblink's asynq task id
 * {@code inflight-action:<txnId>}: while an action is pending a second one is refused. The worker
 * clears the marker once the action is final ({@link #completed}); its TTL bounds how long a lost
 * worker can block the hold.
 */
public class RedisInflightActionQueue implements InflightActionQueue {

  public static final String ENQUEUED_METRIC = "ledger.queue.enqueued.total";

  static final String ENQUEUE =
      """
      if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
        redis.call('XADD', KEYS[2], '*', unpack(ARGV, 3))
        return 1
      end
      return 0
      """;

  static final String COMPLETE =
      """
      if redis.call('GET', KEYS[1]) == ARGV[1] then
        return redis.call('DEL', KEYS[1])
      end
      return 0
      """;

  private final RedissonClient redisson;
  private final Duration pendingTtl;
  private final MeterRegistry meters;

  public RedisInflightActionQueue(
      RedissonClient redisson, Duration pendingTtl, MeterRegistry meters) {
    this.redisson = redisson;
    this.pendingTtl = pendingTtl;
    this.meters = meters;
  }

  @Override
  public boolean enqueue(InflightActionTask task) {
    List<Object> args = new ArrayList<>();
    args.add(task.actionId());
    args.add(Long.toString(pendingTtl.toMillis()));
    for (Map.Entry<String, String> field : task.toFields().entrySet()) {
      args.add(field.getKey());
      args.add(field.getValue());
    }
    Long added =
        redisson
            .getScript(StringCodec.INSTANCE)
            .eval(
                RScript.Mode.READ_WRITE,
                ENQUEUE,
                RScript.ReturnType.LONG,
                List.of(
                    InflightKeys.pending(task.tenantId(), task.transactionId()),
                    InflightKeys.STREAM),
                args.toArray());
    boolean ok = added != null && added == 1L;
    if (ok) {
      LedgerMetrics.counter(meters, ENQUEUED_METRIC, "queue", InflightKeys.STREAM).increment();
    }
    return ok;
  }

  @Override
  public boolean pending(String tenantId, String transactionId) {
    return redisson
        .getBucket(InflightKeys.pending(tenantId, transactionId), StringCodec.INSTANCE)
        .isExists();
  }

  /** Clears the pending marker of {@code task}, unless a newer action has taken it. */
  public void completed(InflightActionTask task) {
    redisson
        .getScript(StringCodec.INSTANCE)
        .eval(
            RScript.Mode.READ_WRITE,
            COMPLETE,
            RScript.ReturnType.LONG,
            List.of(InflightKeys.pending(task.tenantId(), task.transactionId())),
            task.actionId());
  }
}
