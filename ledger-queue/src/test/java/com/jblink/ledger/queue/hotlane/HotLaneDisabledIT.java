package com.jblink.ledger.queue.hotlane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.HotLaneProperties;
import com.jblink.ledger.queue.consumer.LockContentionListener;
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
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * {@code ledger.queue.hot-lane.enabled=false}, the default (D-6, ruling 8): no pair state, no hot
 * lane consumer, the no-op contention listener, and every task on its partition even for a pair
 * whose Redis state still says HOT.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=4"
    })
@Import(LedgerContainersConfiguration.class)
class HotLaneDisabledIT {

  @Autowired ApplicationContext context;
  @Autowired HotLaneProperties properties;
  @Autowired LockContentionListener contention;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;

  @Test
  void switchedOffEveryTaskGoesToItsPartition() {
    String tenant = tenants.create(NewTenant.named("cold", null)).tenant().tenantId();
    Supplier<String> balance =
        () ->
            TenantContext.callAs(
                tenant,
                () -> {
                  String ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
                  return balances
                      .create(
                          new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of()))
                      .balanceId();
                });
    String src = balance.get();
    String dst = balance.get();
    redisson
        .getBucket(
            HotPairs.stateKey(tenant, HotPairs.pairKey(src, dst, "USD")), StringCodec.INSTANCE)
        .set("hot", Duration.ofMinutes(1));

    Transaction parent =
        TenantContext.callAs(
            tenant,
            () ->
                transactions.record(
                    new NewTransaction(
                        BigDecimal.ONE,
                        null,
                        100,
                        "ref_" + UUID.randomUUID(),
                        "cold",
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

    String partition = Partitions.stream(Partitions.of(src, 4));
    await().atMost(Duration.ofSeconds(10)).until(() -> on(partition, parent.transactionId()));
    assertThat(on(Partitions.stream(Partitions.HOT_LANE), parent.transactionId())).isFalse();
    assertThat(properties.enabled()).isFalse();
    assertThat(context.getBeansOfType(HotPairs.class)).isEmpty();
    assertThat(context.getBeansOfType(HotLaneWorker.class)).isEmpty();
    assertThat(contention).isSameAs(LockContentionListener.NONE);
  }

  private boolean on(String stream, String parentId) {
    return redisson
        .<String, String>getStream(stream, StringCodec.INSTANCE)
        .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
        .values()
        .stream()
        .anyMatch(e -> parentId.equals(e.get("parent_transaction_id")));
  }
}
