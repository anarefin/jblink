package com.jblink.ledger.queue.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.queue.QueueTestApplication;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * A queued transaction reaches its partition stream (04 §3.1, §3.2; ADR 0001) against {@code
 * postgres:18} and {@code redis:8}. Ports Jblink {@code TestEnqueueImmediateTransactionSuccess}:
 * the accepted transfer is published right after commit, as a task naming the queue copy.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.queue.number-of-queues=20"})
@Import({LedgerContainersConfiguration.class, QueuedTransactionEnqueueIT.Meters.class})
class QueuedTransactionEnqueueIT {

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired RedissonClient redisson;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  String ledger;

  @BeforeEach
  void freshLedger() {
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @Test
  void anAcceptedTransferIsPublishedToItsSourcePartition() {
    String src = balance();
    String dst = balance();
    Instant before = Instant.now();

    Transaction parent = as(() -> transactions.record(queued(src, dst)));

    String stream = Partitions.stream(Partitions.of(src, 20));
    Map<String, String> task =
        await()
            .atMost(Duration.ofSeconds(10))
            .until(() -> entryFor(stream, parent.transactionId()), t -> t != null);
    assertThat(task)
        .containsEntry("parent_transaction_id", parent.transactionId())
        .containsEntry("attempt", "0")
        .containsKeys("transaction_id", "enqueued_at");
    assertThat(task.get("transaction_id")).startsWith("txn_").isNotEqualTo(parent.transactionId());
    assertThat(Instant.parse(task.get("enqueued_at"))).isAfterOrEqualTo(before.minusSeconds(1));
    assertThat(
            meters
                .get(TransactionEnqueueDispatcher.ENQUEUED_METRIC)
                .tag("queue", stream)
                .counter()
                .count())
        .isPositive();
  }

  private Map<String, String> entryFor(String stream, String parentId) {
    Map<StreamMessageId, Map<String, String>> entries =
        redisson
            .<String, String>getStream(stream, StringCodec.INSTANCE)
            .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX));
    return entries.values().stream()
        .filter(e -> parentId.equals(e.get("parent_transaction_id")))
        .findFirst()
        .orElse(null);
  }

  private NewTransaction queued(String src, String dst) {
    return new NewTransaction(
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
        Map.of());
  }

  private String balance() {
    return as(() -> balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return work.get();
  }
}
