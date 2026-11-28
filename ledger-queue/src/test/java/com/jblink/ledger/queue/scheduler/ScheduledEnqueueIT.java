package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.redisson.client.protocol.ScoredEntry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A scheduled transaction is accepted SCHEDULED and its task waits in {@code ledger:q:delayed} (03
 * §3 step 6; 04 §5; ADR 0001), against {@code postgres:18} and {@code redis:8}. Ports Jblink {@code
 * TestEnqueueScheduledTransaction} ({@code queue_test.go}) and {@code
 * TestEnqueue_ScheduledTransactionIsScheduledAtScheduledFor} ({@code queue_enqueue_test.go}). No
 * mover runs here (the worker is off), so the entry stays put.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=1"
    })
@Import(LedgerContainersConfiguration.class)
class ScheduledEnqueueIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("scheduled", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // TestEnqueueScheduledTransaction: a scheduled transaction is accepted and enqueued.
  @Test
  void testEnqueueScheduledTransaction() {
    Instant scheduledFor = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    Transaction parent =
        as(() -> transactions.record(scheduled(balance(), balance(), scheduledFor)));

    assertThat(parent.status()).isEqualTo(TransactionStatus.SCHEDULED);
    assertThat(parent.scheduledFor()).isEqualTo(scheduledFor);
    assertThat(parent.metaData())
        .containsEntry("QUEUED_PARENT_TRANSACTION", parent.transactionId());
    ScoredEntry<String> entry = awaitDelayed(parent.transactionId());
    JsonNode member = JSON.readTree(entry.getValue());
    assertThat(member.get("f").get("tenant_id").asString()).isEqualTo(tenant);
    assertThat(member.get("f").get("transaction_id").asString())
        .startsWith("txn_")
        .isNotEqualTo(parent.transactionId());
  }

  // TestEnqueue_ScheduledTransactionIsScheduledAtScheduledFor: the task is due at scheduled_for,
  // not immediately, so nothing is on the partition stream yet.
  @Test
  void testEnqueue_ScheduledTransactionIsScheduledAtScheduledFor() {
    String src = balance();
    Instant scheduledFor = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
    Transaction parent = as(() -> transactions.record(scheduled(src, balance(), scheduledFor)));

    ScoredEntry<String> entry = awaitDelayed(parent.transactionId());
    assertThat(entry.getScore().longValue()).isEqualTo(scheduledFor.toEpochMilli());
    JsonNode member = JSON.readTree(entry.getValue());
    assertThat(member.get("t").asString()).isEqualTo(Partitions.stream(Partitions.of(src, 1)));
    assertThat(onStream(Partitions.stream(1), parent.transactionId())).isFalse();
  }

  private ScoredEntry<String> awaitDelayed(String parentId) {
    return await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> delayed(parentId), Optional::isPresent)
        .orElseThrow();
  }

  private Optional<ScoredEntry<String>> delayed(String parentId) {
    return redisson
        .<String>getScoredSortedSet(DelayedQueue.KEY, StringCodec.INSTANCE)
        .entryRange(0, -1)
        .stream()
        .filter(e -> e.getValue().contains("\"" + parentId + "\""))
        .findFirst();
  }

  private boolean onStream(String stream, String parentId) {
    return redisson
        .<String, String>getStream(stream, StringCodec.INSTANCE)
        .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
        .values()
        .stream()
        .anyMatch(e -> parentId.equals(e.get("parent_transaction_id")));
  }

  private NewTransaction scheduled(String src, String dst, Instant scheduledFor) {
    return new NewTransaction(
        new BigDecimal("1"),
        null,
        100,
        "ref_" + UUID.randomUUID(),
        "scheduled",
        "USD",
        src,
        dst,
        true,
        BigDecimal.ZERO,
        false,
        false,
        false,
        null,
        scheduledFor,
        null,
        null,
        Map.of());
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
}
