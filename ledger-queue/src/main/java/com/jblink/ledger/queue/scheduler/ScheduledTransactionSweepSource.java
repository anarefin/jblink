package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.OverdueScheduledTransactions;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.TransactionTask;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;

/**
 * SCHEDULED parents whose {@code scheduled_for} passed more than {@code scheduled-grace} ago and
 * that still have no child (04 §5): their entry in {@code ledger:q:delayed} was lost, or the task
 * after it. Each gets a fresh task straight onto its source's partition stream; the queue copy's
 * reference {@code <ref>_q} is unique, so a task still delivered from elsewhere is a no-op (CG-2).
 */
public class ScheduledTransactionSweepSource implements SweepSource {

  private final RedissonClient redisson;
  private final OverdueScheduledTransactions scheduled;
  private final IdGenerator ids;
  private final int numberOfQueues;
  private final Duration grace;
  private final int batchSize;

  public ScheduledTransactionSweepSource(
      RedissonClient redisson,
      OverdueScheduledTransactions scheduled,
      IdGenerator ids,
      int numberOfQueues,
      Duration grace,
      int batchSize) {
    this.redisson = redisson;
    this.scheduled = scheduled;
    this.ids = ids;
    this.numberOfQueues = numberOfQueues;
    this.grace = grace;
    this.batchSize = batchSize;
  }

  @Override
  public String name() {
    return "scheduled";
  }

  @Override
  public List<Item> overdue(String tenantId, Instant now) {
    return scheduled.findOverdueScheduled(now.minus(grace), batchSize).stream()
        .map(row -> {
          String stream =
              Partitions.stream(Partitions.of(row.partitionBalanceId(), numberOfQueues));
          Map<String, String> fields =
              new TransactionTask(tenantId, ids.next("txn"), row.transactionId(), now, 0, null)
                  .toFields();
          return new Item(
              row.transactionId(),
              () ->
                  redisson
                      .<String, String>getStream(stream, StringCodec.INSTANCE)
                      .add(StreamAddArgs.entries(fields)));
        })
        .toList();
  }
}
