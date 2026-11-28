package com.jblink.ledger.queue.producer;

import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;

/**
 * Delivers {@code ENQUEUE} outbox events (04 §3.1, §3.2; ADR 0001): {@code XADD} of the task to the
 * source balance's partition stream {@code ledger:q:txn:{p}}, {@code p = (fnv1a32(source) mod N) +
 * 1}. The entry holds only the task fields; the worker re-reads Postgres. A repeated delivery adds
 * a second entry for the same queue copy, which the worker's reference check makes a no-op (CG-2).
 *
 * <p>A SCHEDULED task (its payload carries {@code scheduled_for}) is not added to the stream but to
 * the delay ZSET {@code ledger:q:delayed}, scored by {@code scheduled_for}, with the partition
 * stream as its target; the delay mover adds it there once due (04 §5; ADR 0001; ticket 18).
 *
 * <p>A due task goes where the {@link QueueLaneRouter} says: its partition, or the hot-pair lane
 * {@code ledger:q:txn:hot} while its pair is hot (04 §3.6, ticket 19).
 */
public class TransactionEnqueueDispatcher implements OutboxDispatcher {

  public static final String ENQUEUED_METRIC = "ledger.queue.enqueued.total";
  static final String SOURCE_BALANCE_ID = "source_balance_id";
  static final String SCHEDULED_FOR = "scheduled_for";
  static final String DESTINATION_BALANCE_ID = "destination_balance_id";
  static final String CURRENCY = "currency";

  private final RedissonClient redisson;
  private final int numberOfQueues;
  private final MeterRegistry meters;
  private final DelayedQueue delayed;
  private final QueueLaneRouter lanes;

  public TransactionEnqueueDispatcher(
      RedissonClient redisson, int numberOfQueues, MeterRegistry meters, DelayedQueue delayed) {
    this(redisson, numberOfQueues, meters, delayed, QueueLaneRouter.PARTITIONS);
  }

  /** With {@code lanes} choosing between the partition and the hot-pair lane (ticket 19). */
  public TransactionEnqueueDispatcher(
      RedissonClient redisson,
      int numberOfQueues,
      MeterRegistry meters,
      DelayedQueue delayed,
      QueueLaneRouter lanes) {
    this.redisson = redisson;
    this.delayed = delayed;
    this.numberOfQueues = numberOfQueues;
    this.meters = meters;
    this.lanes = lanes;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.ENQUEUE;
  }

  @Override
  public void dispatch(OutboxEvent event) {
    TransactionTask task = TransactionTask.fromFields(event.payload());
    Object source = event.payload().get(SOURCE_BALANCE_ID);
    if (source == null) {
      throw new IllegalArgumentException("ENQUEUE event " + event.id() + " has no source balance");
    }
    String stream = Partitions.stream(Partitions.of(source.toString(), numberOfQueues));
    Object scheduledFor = event.payload().get(SCHEDULED_FOR);
    if (scheduledFor != null) {
      delayed.schedule(stream, task.toFields(), Instant.parse(scheduledFor.toString()));
      LedgerMetrics.counter(meters, ENQUEUED_METRIC, "queue", delayed.key()).increment();
      return;
    }
    Object destination = event.payload().get(DESTINATION_BALANCE_ID);
    Object currency = event.payload().get(CURRENCY);
    String lane =
        lanes.route(
            task,
            stream,
            source.toString(),
            destination == null ? null : destination.toString(),
            currency == null ? null : currency.toString());
    RStream<String, String> target = redisson.getStream(lane, StringCodec.INSTANCE);
    target.add(StreamAddArgs.entries(task.toFields()));
    LedgerMetrics.counter(meters, ENQUEUED_METRIC, "queue", lane).increment();
  }
}
