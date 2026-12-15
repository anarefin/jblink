package com.jblink.ledger.queue.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.queue.QueueTestApplication;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.config.QueueRetryProperties;
import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.queue.lease.WorkerRegistry;
import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueueProperties;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.BalanceLockKeys;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.Counter;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The retry and reject policy on a running partition worker against {@code postgres:18} and {@code
 * redis:8} (04 §3.4, §4; ADR 0002; 03 §14; CG-1). Lock contention is made by holding a balance's
 * lock from the test, with a short {@code lock-wait-timeout}.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.queue.number-of-queues=" + RetryRejectPolicyIT.PARTITIONS,
      "ledger.outbox.poll-interval=200ms",
      "ledger.transaction.lock-wait-timeout=200ms"
    })
@Import({LedgerContainersConfiguration.class, RetryRejectPolicyIT.Meters.class})
class RetryRejectPolicyIT {

  static final int PARTITIONS = 2;

  @Autowired QueuedTransactionProcessor processor;
  @Autowired QueuedTransactionRejecter rejecter;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired BalanceLocker locker;
  @Autowired RedissonClient redisson;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  final List<PartitionWorker> workers = new ArrayList<>();
  final List<DelayedMover> movers = new ArrayList<>();
  DelayedQueue retryDelays;
  final List<String> contended = new java.util.concurrent.CopyOnWriteArrayList<>();
  String ledger;

  @BeforeEach
  void freshQueues() {
    redisson.getKeys().deleteByPattern("ledger:q:*");
    redisson.getKeys().deleteByPattern(PartitionLeases.KEY_PREFIX + "*");
    redisson.getKeys().delete(WorkerRegistry.KEY);
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @AfterEach
  void stopWorkers() {
    workers.forEach(PartitionWorker::stop);
    movers.forEach(DelayedMover::stop);
  }

  // ADR 0002 poison message: a transfer that keeps failing with a retryable error (its
  // destination's lock is held elsewhere) blocks its partition only for the inline retries, then
  // waits on the retry stream while the partition's later transfers are applied; once the lock is
  // free it is applied from the retry stream.
  @Test
  void aPoisonTransactionLeavesItsPartitionAndIsAppliedFromTheRetryStreamLater() throws Exception {
    PartitionWorker worker = start(retrySettings(20));
    String src = balance();
    String blocked = balance();
    String open = balance();
    int partition = Partitions.of(src, PARTITIONS);
    BalanceLocker.Held held =
        locker.tryAcquire(
            BalanceLockKeys.of(List.of(blocked)), Duration.ofSeconds(1), Duration.ofMinutes(1));
    assertThat(held).isNotNull();
    String poison;
    List<String> later = new ArrayList<>();
    try {
      await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 2);
      poison = queue(src, blocked, "1").transactionId();
      for (int i = 0; i < 5; i++) {
        later.add(queue(src, open, "1").transactionId());
      }

      await().atMost(Duration.ofSeconds(20)).until(() -> copies(later).size() == later.size());
      assertThat(copies(List.of(poison))).isEmpty();
      QueueInspector inspector = new QueueInspector(redisson, PARTITIONS, "ledger-workers");
      assertThat(
              inspector.partitions().get(partition - 1).retrying() + inspector.retriesBackingOff())
          .isEqualTo(1);
      assertThat(retries("lock_contention")).isGreaterThanOrEqualTo(4);
      assertThat(contended).contains(poison);
    } finally {
      held.close();
    }

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> statusOfCopy(poison).equals(List.of("APPLIED")));
    assertThat(copies(List.of(poison))).hasSize(1);
    await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> new RetryStream(redisson, partition).size() == 0 && retryDelays.size() == 0);
    assertThat(as(() -> balances.get(open, false)).balance()).isEqualTo(BigInteger.valueOf(500));
    assertThat(as(() -> balances.get(blocked, false)).balance()).isEqualTo(BigInteger.valueOf(100));
  }

  // Spec §12, quirk 5: with the balance lock held throughout, each transfer runs 1 + max-retry-
  // attempts (5) times, each run one lock wait and one contention, then gets a REJECTED copy;
  // no balance moves. The two transfers share a pair, so the first runs the batch path.
  @Test
  void aLockHeldThroughoutRunsSixTimesThenIsRejectedAndNoBalanceMoves() throws Exception {
    start(retrySettings(5));
    String src = balance();
    String dst = balance();
    BalanceLocker.Held held =
        locker.tryAcquire(
            BalanceLockKeys.of(List.of(dst)), Duration.ofSeconds(1), Duration.ofMinutes(1));
    assertThat(held).isNotNull();
    try {
      Transaction first = queue(src, dst, "1");
      Transaction second = queue(src, dst, "2");

      for (Transaction parent : List.of(first, second)) {
        await()
            .atMost(Duration.ofSeconds(30))
            .until(() -> statusOfCopy(parent.transactionId()).equals(List.of("REJECTED")));
        assertThat(contended.stream().filter(parent.transactionId()::equals).count()).isEqualTo(6);
      }
      for (String id : List.of(src, dst)) {
        var b = as(() -> balances.get(id, false));
        assertThat(b.balance()).isZero();
        assertThat(b.version()).isEqualTo(1);
      }
    } finally {
      held.close();
    }
  }

  // TestProcessTransaction_InsufficientFundsRejects on the worker: rejected at once with the
  // REJECTED copy and its reason, and neither balance moves.
  @Test
  void anInsufficientFundsTransferIsRejectedAtOnceAndNoBalanceMoves() {
    start(retrySettings(5));
    String src = balance();
    String dst = balance();
    double retriedBefore = retries("insufficient_funds");

    Transaction parent = queueStrict(src, dst, "75");

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> statusOfCopy(parent.transactionId()).equals(List.of("REJECTED")));
    assertThat(rejectionReason(parent.transactionId()))
        .isEqualTo("insufficient funds in source balance");
    for (String id : List.of(src, dst)) {
      var b = as(() -> balances.get(id, false));
      assertThat(b.balance()).isZero();
      assertThat(b.version()).isEqualTo(1);
    }
    assertThat(retries("insufficient_funds")).isEqualTo(retriedBefore);
    assertThat(stream(src).size()).isZero();
  }

  // ADR 0002, CG-1: two queued debits compete for funds that cover one; the loser is REJECTED and
  // nothing is spent twice.
  @Test
  void twoQueuedDebitsCompeteAndTheLoserIsRejectedWithNoDoubleSpend() {
    start(retrySettings(5));
    String src = balance();
    String dst = balance();
    fund(src, "100");

    Transaction first = queueStrict(src, dst, "60");
    Transaction second = queueStrict(src, dst, "60");

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            statusOfCopy(first.transactionId()).size() + statusOfCopy(second.transactionId()).size()
                == 2);
    List<String> outcomes = new ArrayList<>(statusOfCopy(first.transactionId()));
    outcomes.addAll(statusOfCopy(second.transactionId()));
    assertThat(outcomes).containsExactlyInAnyOrder("APPLIED", "REJECTED");
    assertThat(as(() -> balances.get(src, false)).balance()).isEqualTo(BigInteger.valueOf(4000));
    assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(6000));
  }

  // 09 §1: with ledger.queue.insufficient-fund-retries on, a debit that cannot be covered yet is
  // retried, and is applied once the funds arrive.
  @Test
  void withInsufficientFundRetriesOnTheDebitIsAppliedOnceFundsArrive() {
    start(retrySettings(50, true));
    String src = balance();
    String dst = balance();

    double retriedBefore = retries("insufficient_funds");
    Transaction parent = queueStrict(src, dst, "30");
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> retries("insufficient_funds") >= retriedBefore + 4);
    assertThat(statusOfCopy(parent.transactionId())).isEmpty();
    fund(src, "30");

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> statusOfCopy(parent.transactionId()).equals(List.of("APPLIED")));
    assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(3000));
  }

  // 04 §3.1: an entry no worker can read is moved to ledger:q:dlq with its error and counted, it
  // is acknowledged on its partition, and the partition keeps going.
  @Test
  void anUnreadableEntryIsDeadLetteredCountedAndThePartitionKeepsGoing() {
    String src = balance();
    int partition = Partitions.of(src, PARTITIONS);
    stream(src).add(StreamAddArgs.entries(Map.of("not", "a task")));
    start(retrySettings(5));

    Transaction parent = queue(src, balance(), "1");

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> statusOfCopy(parent.transactionId()).equals(List.of("APPLIED")));
    QueueInspector inspector = new QueueInspector(redisson, PARTITIONS, "ledger-workers");
    QueueInspector.PartitionStatus status = inspector.partitions().get(partition - 1);
    assertThat(status.depth()).isZero();
    assertThat(status.deadLettered()).isEqualTo(1);
    assertThat(inspector.deadLetters()).isEqualTo(1);
    var entry =
        redisson
            .<String, String>getStream(DeadLetterQueue.STREAM, StringCodec.INSTANCE)
            .range(
                org.redisson.api.stream.StreamRangeArgs.startId(
                        org.redisson.api.stream.StreamMessageId.MIN)
                    .endId(org.redisson.api.stream.StreamMessageId.MAX))
            .values()
            .iterator()
            .next();
    assertThat(entry)
        .containsEntry("not", "a task")
        .containsEntry(DeadLetterQueue.PARTITION, Integer.toString(partition))
        .containsEntry(DeadLetterQueue.SOURCE, Partitions.stream(partition));
    assertThat(entry.get(DeadLetterQueue.ERROR)).contains("malformed transaction task");
    Counter dlq =
        meters.find(DeadLetterQueue.METRIC).tag("partition", Integer.toString(partition)).counter();
    assertThat(dlq).isNotNull();
    assertThat(dlq.count()).isEqualTo(1);
  }

  private QueueRetryProperties retrySettings(int maxRetryAttempts) {
    return retrySettings(maxRetryAttempts, false);
  }

  private QueueRetryProperties retrySettings(
      int maxRetryAttempts, boolean insufficientFundRetries) {
    return new QueueRetryProperties(
        insufficientFundRetries,
        maxRetryAttempts,
        false,
        3,
        Duration.ofMillis(20),
        Duration.ofMillis(100),
        Duration.ofMillis(300),
        Duration.ofMillis(50));
  }

  private PartitionWorker start(QueueRetryProperties retry) {
    String id = "retry-" + UUID.randomUUID();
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
    retryDelays = new DelayedQueue(redisson, RetryStream.DELAYED);
    DelayedMover mover =
        new DelayedMover(
            redisson,
            retryDelays,
            RetryStream.DELAYED_NAME + "-" + id,
            new DelayedQueueProperties(Duration.ofMillis(50), 500, Duration.ofSeconds(5)),
            Clock.systemUTC(),
            meters);
    movers.add(mover);
    mover.start();
    RetryRejectPolicy policy =
        new RetryRejectPolicy(
            redisson,
            processor,
            rejecter,
            new DeadLetterQueue(redisson, meters, Clock.systemUTC()),
            retryDelays,
            task -> contended.add(task.parentTransactionId()),
            retry,
            Clock.systemUTC(),
            meters);
    PartitionWorker worker =
        new PartitionWorker(
            redisson,
            processor,
            policy,
            properties,
            id,
            Clock.systemUTC(),
            meters,
            ObservationRegistry.NOOP);
    workers.add(worker);
    worker.start();
    return worker;
  }

  private double retries(String reason) {
    Counter c = meters.find(RetryRejectPolicy.RETRIES_METRIC).tag("reason", reason).counter();
    return c == null ? 0 : c.count();
  }

  private org.redisson.api.RStream<String, String> stream(String source) {
    return redisson.getStream(
        Partitions.stream(Partitions.of(source, PARTITIONS)), StringCodec.INSTANCE);
  }

  /** The parents among {@code parents} that have a queue copy, in the order copies were written. */
  private List<String> copies(List<String> parents) {
    return query(
            "SELECT parent_transaction FROM ledger.transactions WHERE"
                + " reference LIKE '%\\_q' ORDER BY id",
            rs -> rs.getString(1))
        .stream()
        .filter(parents::contains)
        .toList();
  }

  private List<String> statusOfCopy(String parent) {
    return query(
            "SELECT parent_transaction, status FROM ledger.transactions WHERE"
                + " reference LIKE '%\\_q'",
            rs -> rs.getString(1) + "=" + rs.getString(2))
        .stream()
        .filter(r -> r.startsWith(parent + "="))
        .map(r -> r.substring(parent.length() + 1))
        .toList();
  }

  private String rejectionReason(String parent) {
    return query(
            "SELECT parent_transaction, meta_data->>'jblink_rejection_reason' FROM"
                + " ledger.transactions WHERE status = 'REJECTED'",
            rs -> rs.getString(1) + "=" + rs.getString(2))
        .stream()
        .filter(r -> r.startsWith(parent + "="))
        .map(r -> r.substring(parent.length() + 1))
        .findFirst()
        .orElseThrow();
  }

  private interface Row<T> {
    T map(ResultSet rs) throws SQLException;
  }

  private <T> List<T> query(String sql, Row<T> row) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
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

  /** A queued transfer allowed to overdraw. */
  private Transaction queue(String src, String dst, String amount) {
    return record(src, dst, amount, true, false);
  }

  /** A queued transfer that needs the funds. */
  private Transaction queueStrict(String src, String dst, String amount) {
    return record(src, dst, amount, false, false);
  }

  /** Credits {@code dst} at once from an overdrawn funding balance. */
  private void fund(String dst, String amount) {
    record(balance(), dst, amount, true, true);
  }

  private Transaction record(
      String src, String dst, String amount, boolean allowOverdraft, boolean skipQueue) {
    Map<String, Object> meta = new LinkedHashMap<>();
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal(amount),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "retry",
                "USD",
                src,
                dst,
                allowOverdraft,
                BigDecimal.ZERO,
                false,
                false,
                skipQueue,
                null,
                null,
                null,
                null,
                meta)));
  }

  private String balance() {
    return as(() -> balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return work.get();
  }
}
