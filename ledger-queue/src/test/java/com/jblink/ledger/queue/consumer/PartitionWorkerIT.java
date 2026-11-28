package com.jblink.ledger.queue.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.queue.lease.WorkerRegistry;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The partition worker against {@code postgres:18} and {@code redis:8} (04 §3.3, §4; D-4; ADR 0001;
 * 10 §4). Each "instance" is a {@link PartitionWorker} on its own Redisson client (its own lease
 * owner and watchdog, 3 s here), so killing an instance is shutting its client down. The
 * application context publishes the tasks (outbox relay) and applies them (the processor).
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=" + PartitionWorkerIT.PARTITIONS,
      "ledger.outbox.poll-interval=200ms"
    })
@Import({LedgerContainersConfiguration.class, PartitionWorkerIT.Meters.class})
class PartitionWorkerIT {

  static final int PARTITIONS = 4;
  static final long WATCHDOG_MS = 3000;

  @Autowired QueuedTransactionProcessor processor;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  final List<RedissonClient> clients = new ArrayList<>();
  final List<PartitionWorker> workers = new ArrayList<>();
  String tenant;
  String ledger;

  @BeforeEach
  void freshQueues() {
    redisson.getKeys().deleteByPattern("ledger:q:txn:*");
    redisson.getKeys().deleteByPattern(PartitionLeases.KEY_PREFIX + "*");
    redisson.getKeys().delete(WorkerRegistry.KEY);
    tenant = tenants.create(NewTenant.named("partitions", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @AfterEach
  void stopInstances() {
    workers.forEach(PartitionWorker::stop);
    clients.stream().filter(c -> !c.isShutdown()).forEach(RedissonClient::shutdown);
  }

  // TestRunWorkers_LifecycleStartsAndShutsDown: a lone instance leases every partition, and a
  // graceful stop finishes the message in progress, then releases the leases.
  @Test
  void aLoneInstanceLeasesEveryPartitionAndAGracefulStopReleasesThem() throws Exception {
    CountDownLatch inProgress = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    PartitionWorker worker =
        start(
            "lone",
            task -> {
              inProgress.countDown();
              awaitLatch(release);
              return processor.process(task);
            });
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> worker.heldPartitions().size() == PARTITIONS);
    for (int p = 1; p <= PARTITIONS; p++) {
      assertThat(PartitionLeases.holder(redisson, p)).contains("lone");
    }

    String src = balance();
    Transaction parent = queue(src, balance());
    assertThat(inProgress.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    Thread stopper = Thread.ofVirtual().start(worker::stop);
    Thread.sleep(300);
    release.countDown();
    stopper.join(Duration.ofSeconds(20));

    assertThat(worker.isRunning()).isFalse();
    assertThat(copiesOf(List.of(parent.transactionId()))).hasSize(1);
    assertThat(stream(src).size()).isZero();
    for (int p = 1; p <= PARTITIONS; p++) {
      assertThat(PartitionLeases.holder(redisson, p)).isEmpty();
    }
    assertThat(redisson.getScoredSortedSet(WorkerRegistry.KEY).isEmpty()).isTrue();
    assertThat(meters.find(PartitionConsumer.PROCESSING_METRIC).tag("result", "applied").timer())
        .isNotNull();
    assertThat(meters.find(PartitionWorker.DEPTH_METRIC).tag("partition", "1").gauge()).isNotNull();
  }

  // 04 §4: each partition has exactly one holder, and no instance exceeds ceil(N/2)+1.
  @Test
  void twoInstancesShareThePartitionsWithOneHolderEach() {
    PartitionWorker a = start("a", processor);
    await().atMost(Duration.ofSeconds(10)).until(() -> a.heldPartitions().size() == PARTITIONS);
    PartitionWorker b = start("b", processor);

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          Set<Integer> ofA = a.heldPartitions();
          Set<Integer> ofB = b.heldPartitions();
          assertThat(ofB).isNotEmpty();
          assertThat(ofA).doesNotContainAnyElementsOf(ofB);
          Set<Integer> held = new HashSet<>(ofA);
          held.addAll(ofB);
          assertThat(held).hasSize(PARTITIONS);
          assertThat(ofA.size()).isLessThanOrEqualTo(3);
          for (int p : ofB) {
            assertThat(PartitionLeases.holder(redisson, p)).contains("b");
          }
        });
  }

  // D-4 (10 §4 "strict FIFO per partition"): queued debits from one source are applied in
  // acceptance order, and balances equal the sum of APPLIED rows (BAL-1).
  @Test
  void queuedDebitsFromOneSourceAreAppliedInAcceptanceOrder() {
    start("fifo", processor);
    String src = balance();
    String dst = balance();
    List<String> accepted = new ArrayList<>();
    for (int i = 0; i < 30; i++) {
      accepted.add(queue(src, dst).transactionId());
    }

    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> copiesOf(accepted).size() == accepted.size());

    assertThat(copiesOf(accepted)).containsExactlyElementsOf(accepted);
    assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(3000));
    assertBalancesEqualAppliedRows(src, dst);
  }

  // 10 §4 kill-worker: the lease holder dies mid-stream; its leases move to another instance after
  // the watchdog stops, its unacknowledged messages are claimed after the visibility timeout, and
  // every QUEUED parent ends with exactly one queue copy.
  @Test
  void whenTheLeaseHolderDiesItsPartitionsMoveAndNothingIsLostOrDoubled() {
    RedissonClient doomed = client();
    PartitionWorker a =
        start(
            "doomed",
            doomed,
            task -> {
              sleep(40);
              return processor.process(task);
            });
    await().atMost(Duration.ofSeconds(10)).until(() -> a.heldPartitions().size() == PARTITIONS);
    List<String> sources = List.of(balance(), balance(), balance(), balance(), balance());
    String dst = balance();
    List<String> accepted = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      accepted.add(queue(sources.get(i % sources.size()), dst).transactionId());
    }
    await().atMost(Duration.ofSeconds(20)).until(() -> copiesOf(accepted).size() >= 5);

    doomed.shutdown();
    assertThat(copiesOf(accepted).size()).isLessThan(accepted.size());
    PartitionWorker b = start("survivor", processor);

    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> copiesOf(accepted).size() == accepted.size());
    await().atMost(Duration.ofSeconds(10)).until(() -> b.heldPartitions().size() == PARTITIONS);
    assertThat(copyCountsPerParent(accepted)).allSatisfy(n -> assertThat(n).isEqualTo(1));
    assertThat(as(() -> balances.get(dst, false)).balance())
        .isEqualTo(BigInteger.valueOf(100L * accepted.size()));
    for (String src : sources) {
      assertBalancesEqualAppliedRows(src, dst);
    }
  }

  // TestProcessTransaction_MalformedPayload: an entry that is not a task is never acknowledged
  // under ticket 14's LeaveUnacknowledged policy
  // (RetryRejectPolicyIT covers the dead-lettering), and the partition keeps going.
  @Test
  void aMalformedEntryIsLeftPendingAndThePartitionKeepsGoing() {
    String src = balance();
    int partition = Partitions.of(src, PARTITIONS);
    stream(src).add(StreamAddArgs.entries(Map.of("not", "a task")));
    start("malformed", processor);

    Transaction parent = queue(src, balance());

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> copiesOf(List.of(parent.transactionId())).size() == 1);
    // The copy commits before the worker acknowledges its entry (XACK after commit), so the good
    // entry can still be pending for a moment: wait for the acknowledgement (item 11).
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          QueueInspector.PartitionStatus status =
              new QueueInspector(redisson, PARTITIONS, "ledger-workers")
                  .partitions()
                  .get(partition - 1);
          assertThat(status.depth()).isEqualTo(1);
          assertThat(status.pending()).isEqualTo(1);
          assertThat(status.leaseOwner()).isEqualTo("malformed");
        });
  }

  private PartitionWorker start(String id, QueuedTransactionProcessor p) {
    return start(id, client(), p);
  }

  private PartitionWorker start(String id, RedissonClient client, QueuedTransactionProcessor p) {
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
            meters,
            ObservationRegistry.NOOP);
    workers.add(worker);
    worker.start();
    return worker;
  }

  private RedissonClient client() {
    Config config = new Config();
    config.setLockWatchdogTimeout(WATCHDOG_MS);
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    RedissonClient client = Redisson.create(config);
    clients.add(client);
    return client;
  }

  private org.redisson.api.RStream<String, String> stream(String source) {
    return redisson.getStream(
        Partitions.stream(Partitions.of(source, PARTITIONS)), StringCodec.INSTANCE);
  }

  /** The parents of the queue copies of {@code parents}, in the order the copies were written. */
  private List<String> copiesOf(List<String> parents) {
    return query(
            "SELECT parent_transaction FROM ledger.transactions WHERE tenant_id = ?"
                + " AND reference LIKE '%\\_q' ORDER BY id",
            rs -> rs.getString(1))
        .stream()
        .filter(parents::contains)
        .toList();
  }

  private List<Long> copyCountsPerParent(List<String> parents) {
    List<Long> counts = new ArrayList<>();
    for (String parent : parents) {
      counts.add(copiesOf(List.of(parent)).stream().count());
    }
    return counts;
  }

  /** BAL-1: each balance's credit and debit equal the sums of its APPLIED rows. */
  private void assertBalancesEqualAppliedRows(String... ids) {
    for (String id : ids) {
      BigInteger credits = sum("destination", id);
      BigInteger debits = sum("source", id);
      var b = as(() -> balances.get(id, false));
      assertThat(b.creditBalance()).as("credit of " + id).isEqualTo(credits);
      assertThat(b.debitBalance()).as("debit of " + id).isEqualTo(debits);
      assertThat(b.balance()).isEqualTo(credits.subtract(debits));
    }
  }

  private BigInteger sum(String side, String id) {
    return query(
            "SELECT coalesce(sum(precise_amount), 0) FROM ledger.transactions WHERE tenant_id = ?"
                + " AND status = 'APPLIED' AND "
                + side
                + " = '"
                + id
                + "'",
            rs -> rs.getBigDecimal(1).toBigIntegerExact())
        .getFirst();
  }

  private interface Row<T> {
    T map(ResultSet rs) throws SQLException;
  }

  private <T> List<T> query(String sql, Row<T> row) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, tenant);
      List<T> result = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          result.add(row.map(rs));
        }
      }
      return result;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private Transaction queue(String src, String dst) {
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal("1"),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "queued",
                "USD",
                src,
                dst,
                true,
                BigDecimal.ZERO,
                false,
                false,
                false,
                null,
                null,
                null,
                null,
                Map.of())));
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
