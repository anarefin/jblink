package com.jblink.ledger.queue.hotlane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.config.QueueProperties;
import com.jblink.ledger.queue.consumer.FailurePolicy;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * A hot-lane entry lost from Redis (04 §3.6, §6; tickets 17 and 19): the QUEUED rows stay in
 * Postgres, recovery replays them once (as a batch), and a late redelivery of the lost entry on the
 * hot lane is acknowledged without a second effect.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=4",
      "ledger.queue.hot-lane.enabled=true"
    })
@Import({LedgerContainersConfiguration.class, HotLaneRecoveryIT.Clocks.class})
class HotLaneRecoveryIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }
  }

  @Autowired HotPairs pairs;
  @Autowired HotLaneProperties hotLane;
  @Autowired QueueProperties queue;
  @Autowired FailurePolicy failures;
  @Autowired QueuedTransactionProcessor processor;
  @Autowired QueuedTransactionRecovery recovery;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;
  @Autowired MutableClock clock;

  String tenant;
  String ledger;

  @Test
  void aLostHotLaneEntryIsRecoveredOnceAndALateRedeliveryHasNoEffect() {
    clock.set(Instant.now());
    tenant = tenants.create(NewTenant.named("hot-recovery", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    String src = balance();
    String dst = balance();
    pairs.activateHot(tenant, HotPairs.pairKey(src, dst, "USD"));
    List<Transaction> parents = List.of(queue(src, dst), queue(src, dst));
    RStream<String, String> lane = redisson.getStream(hotLane.queueName(), StringCodec.INSTANCE);
    List<Map<String, String>> lost =
        parents.stream().map(p -> awaitEntry(lane, p.transactionId())).toList();
    for (Map.Entry<StreamMessageId, Map<String, String>> e : entries(lane).entrySet()) {
      if (tenant.equals(e.getValue().get("tenant_id"))) {
        lane.remove(e.getKey()); // Redis lost them
      }
    }

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5)));

    assertThat(run.failed()).isZero();
    assertThat(parents.stream().map(this::copyStatus).toList())
        .containsOnly(TransactionStatus.APPLIED);
    assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(200));

    // The lost entries come back late on the hot lane; its consumer acknowledges them.
    lost.forEach(fields -> lane.add(StreamAddArgs.entries(fields)));
    HotLaneWorker worker =
        new HotLaneWorker(
            redisson,
            processor,
            failures,
            queue,
            hotLane,
            "hot-recovery",
            new SimpleMeterRegistry(),
            ObservationRegistry.NOOP);
    try {
      worker.start();
      await()
          .atMost(Duration.ofSeconds(15))
          .until(() ->
              entries(lane).values().stream().noneMatch(f -> tenant.equals(f.get("tenant_id"))));
    } finally {
      worker.stop();
    }
    assertThat(as(() -> balances.get(dst, false)).balance()).isEqualTo(BigInteger.valueOf(200));
    assertThat(as(() -> recovery.recoverBoundTenant(Duration.ofMinutes(5))).examined()).isZero();
  }

  private Map<String, String> awaitEntry(RStream<String, String> lane, String parentId) {
    return await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () ->
                entries(lane).values().stream()
                    .filter(f -> parentId.equals(f.get("parent_transaction_id")))
                    .findFirst()
                    .orElse(null),
            f -> f != null);
  }

  private static Map<StreamMessageId, Map<String, String>> entries(RStream<String, String> lane) {
    return lane.range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX));
  }

  private @Nullable TransactionStatus copyStatus(Transaction parent) {
    try {
      return as(() -> queries.getByReference(parent.reference() + "_q")).status();
    } catch (RuntimeException e) {
      return null;
    }
  }

  private Transaction queue(String src, String dst) {
    return as(() ->
        transactions.record(
            new NewTransaction(
                BigDecimal.ONE,
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "hot",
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
}
