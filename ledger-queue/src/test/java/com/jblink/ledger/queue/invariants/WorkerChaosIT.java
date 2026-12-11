package com.jblink.ledger.queue.invariants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.consumer.LeaveUnacknowledged;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.queue.lease.WorkerRegistry;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * Jledger 08 chaos (spec Phase 2 item 5): a partition worker killed mid-batch and restarted, and a
 * stream entry delivered twice, cost time but never correctness. Each worker "instance" runs on its
 * own Redisson client, so killing it is shutting that client down (as in {@code
 * PartitionWorkerIT}).
 */
@Tag("chaos")
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=" + WorkerChaosIT.PARTITIONS,
      "ledger.outbox.poll-interval=100ms"
    })
@Import(LedgerContainersConfiguration.class)
class WorkerChaosIT {

  static final int PARTITIONS = 4;

  @Autowired ApplicationContext ctx;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired RedissonClient redisson;

  final List<RedissonClient> clients = new ArrayList<>();
  final List<PartitionWorker> workers = new ArrayList<>();

  @BeforeEach
  void freshQueues() {
    redisson.getKeys().deleteByPattern(Partitions.STREAM_PREFIX + "*");
    redisson.getKeys().deleteByPattern(PartitionLeases.KEY_PREFIX + "*");
    redisson.getKeys().delete(WorkerRegistry.KEY);
  }

  @AfterEach
  void stopInstances() {
    workers.forEach(PartitionWorker::stop);
    clients.stream().filter(c -> !c.isShutdown()).forEach(RedissonClient::shutdown);
  }

  @Test
  void aWorkerKilledMidBatchAndRestartedAppliesEveryMessageOnce() {
    LedgerScenario s = new LedgerScenario(ctx, "worker-restart", 4, 10_000);
    RedissonClient doomed = client();
    start(
        "doomed",
        doomed,
        task -> {
          sleep(40);
          return processor.process(task);
        });
    List<String> parents = new ArrayList<>();
    for (int i = 0; i < 48; i++) {
      String from = s.accounts.get(i % 4);
      String to = s.accounts.get((i % 4 + 1 + (i / 4) % 3) % 4);
      parents.add(s.queued(from, to, 1 + i).transactionId());
    }
    await().atMost(Duration.ofSeconds(20)).until(() -> applied(s, parents) >= 5);

    doomed.shutdown(); // killed mid-batch: its pending entries are claimed after visibility
    assertThat(applied(s, parents)).isLessThan(parents.size());
    start("restarted", client(), processor);

    s.awaitQueuesDrained(Duration.ofSeconds(60));
    assertThat(parents).allSatisfy(p -> assertThat(s.copiesOf(p)).as(p).isEqualTo(1));
    s.checker().assertHolds();
  }

  @Test
  void aStreamEntryDeliveredTwiceIsAppliedOnce() {
    LedgerScenario s = new LedgerScenario(ctx, "double-delivery", 3, 10_000);
    List<Transaction> parents = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      parents.add(s.queued(s.accounts.get(i % 3), s.accounts.get((i + 1) % 3), 10 + i));
    }
    // No worker yet: wait for the relay to publish, then deliver every entry a second time.
    await().atMost(Duration.ofSeconds(20)).until(() -> entries().size() >= parents.size());
    List<Entry> original = entries();
    for (var entry : original) {
      stream(entry.partition()).add(StreamAddArgs.entries(entry.fields()));
    }
    assertThat(entries()).hasSize(2 * parents.size());

    start("dedupe", client(), processor);

    s.awaitQueuesDrained(Duration.ofSeconds(60));
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingAcrossPartitions() == 0);
    List<String> settled = s.state();
    assertThat(parents)
        .allSatisfy(p -> assertThat(s.copiesOf(p.transactionId())).as(p.reference()).isEqualTo(1));
    // A late third delivery after everything settled changes nothing either.
    for (var entry : original) {
      stream(entry.partition()).add(StreamAddArgs.entries(entry.fields()));
    }
    await().atMost(Duration.ofSeconds(30)).until(() -> pendingAcrossPartitions() == 0);
    await().pollDelay(Duration.ofMillis(500)).until(() -> true);
    assertThat(s.state()).containsExactlyElementsOf(settled);
    s.checker().assertHolds();
  }

  private record Entry(int partition, Map<String, String> fields) {}

  private List<Entry> entries() {
    List<Entry> all = new ArrayList<>();
    for (int partition = 1; partition <= PARTITIONS; partition++) {
      int p = partition;
      stream(p)
          .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
          .values()
          .forEach(fields -> all.add(new Entry(p, fields)));
    }
    return all;
  }

  private long pendingAcrossPartitions() {
    long pending = 0;
    for (int p = 1; p <= PARTITIONS; p++) {
      RStream<String, String> stream = stream(p);
      if (stream.isExists()) {
        try {
          pending += stream.getPendingInfo("ledger-workers").getTotal();
        } catch (RuntimeException noGroupYet) {
          // the consumer group is created when the partition is first leased
        }
      }
    }
    return pending;
  }

  private RStream<String, String> stream(int partition) {
    return redisson.getStream(Partitions.stream(partition), StringCodec.INSTANCE);
  }

  private long applied(LedgerScenario s, List<String> parents) {
    return parents.stream().filter(p -> s.copiesOf(p) > 0).count();
  }

  private void start(String id, RedissonClient client, QueuedTransactionProcessor p) {
    QueueProperties properties =
        new QueueProperties(
            PARTITIONS,
            new QueueProperties.Worker(
                true,
                id,
                "ledger-workers",
                Duration.ofSeconds(2),
                Duration.ofMillis(200),
                Duration.ofMillis(300),
                Duration.ofSeconds(2),
                Duration.ofSeconds(10)));
    PartitionWorker worker =
        new PartitionWorker(
            client,
            p,
            new LeaveUnacknowledged(),
            properties,
            id,
            Clock.systemUTC(),
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP);
    workers.add(worker);
    worker.start();
  }

  private RedissonClient client() {
    Config config = new Config();
    config.setLockWatchdogTimeout(3000);
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    RedissonClient client = Redisson.create(config);
    clients.add(client);
    return client;
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
