package com.jblink.ledger.queue.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.webhook.WebhookStream;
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
import com.jblink.ledger.testsupport.LedgerContainers;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

/**
 * 10 §4 resilience: "outbox delivers after a DB commit when the immediate publish failed" (CG-5,
 * D-2). Redis sits behind Toxiproxy; with the proxy down the transfer is still accepted, its QUEUED
 * row and ENQUEUE event are committed, and delivery attempts fail and back off. Once Redis is
 * reachable again the relay delivers the task and completes the event.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.outbox.poll-interval=200ms",
      "ledger.outbox.backoff-base=200ms",
      "ledger.outbox.backoff-max=1s",
      "ledger.outbox.max-attempts=100"
    })
@Import(OutboxRedisOutageIT.FastFailingRedis.class)
class OutboxRedisOutageIT {

  static final Network NETWORK = Network.newNetwork();
  static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8")
          .withNetwork(NETWORK)
          .withNetworkAliases("redis")
          .withExposedPorts(6379);
  static final ToxiproxyContainer TOXIPROXY =
      new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.12.0").withNetwork(NETWORK);
  static final Proxy PROXY;

  static {
    LedgerContainers.startAndMigrate();
    REDIS.start();
    TOXIPROXY.start();
    try {
      PROXY =
          new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort())
              .createProxy("redis", "0.0.0.0:8666", "redis:6379");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", LedgerContainers::jdbcUrl);
    registry.add("spring.datasource.username", () -> LedgerContainers.APP_USER);
    registry.add("spring.datasource.password", () -> LedgerContainers.APP_PASSWORD);
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
    registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
    registry.add("ledger.datasource.admin.maximum-pool-size", () -> "2");
    registry.add("ledger.datasource.admin.username", () -> LedgerContainers.ADMIN_USER);
    registry.add("ledger.datasource.admin.password", () -> LedgerContainers.ADMIN_PASSWORD);
    registry.add(
        "spring.data.redis.url",
        () -> "redis://%s:%d".formatted(TOXIPROXY.getHost(), TOXIPROXY.getMappedPort(8666)));
  }

  /** Commands against the cut Redis fail within about a second instead of retrying for long. */
  @TestConfiguration(proxyBeanMethods = false)
  static class FastFailingRedis {
    @Bean
    RedissonAutoConfigurationCustomizer fastFailingRedis() {
      return config ->
          config.useSingleServer().setTimeout(500).setConnectTimeout(500).setRetryAttempts(1);
    }
  }

  @AfterAll
  static void stop() {
    TOXIPROXY.stop();
    REDIS.stop();
    NETWORK.close();
  }

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;

  String tenant = "";

  @Test
  void theOutboxDeliversAfterCommitWhenTheImmediatePublishFailed() throws IOException {
    tenant = tenants.create(NewTenant.named("outage", null)).tenant().tenantId();
    String ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    String src = balance(ledger);
    String dst = balance(ledger);

    PROXY.disable();
    Transaction parent;
    try {
      parent = as(() -> transactions.record(queued(src, dst)));

      // Accepted and durable although Redis is unreachable (CG-5).
      assertThat(parent.status()).isEqualTo(TransactionStatus.QUEUED);
      await()
          .atMost(Duration.ofSeconds(20))
          .untilAsserted(() -> {
            Map<String, Object> event = event(parent.transactionId());
            assertThat(event.get("status")).isNotEqualTo("completed");
            assertThat((Integer) event.get("attempts")).isGreaterThanOrEqualTo(1);
            assertThat(event.get("last_error")).isNotNull();
          });
    } finally {
      PROXY.enable();
    }

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> assertThat(event(parent.transactionId())).containsEntry("status", "completed"));
    String stream = Partitions.stream(Partitions.of(src, 20));
    assertThat(
            redisson
                .<String, String>getStream(stream, StringCodec.INSTANCE)
                .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
                .values())
        .anySatisfy(task ->
            assertThat(task)
                .containsEntry("parent_transaction_id", parent.transactionId())
                .containsEntry("tenant_id", tenant));
  }

  // Ticket 26 (10 §4): a webhook event committed while Redis is cut reaches the delivery queue
  // once Redis is back, with its body rendered from the committed entity.
  @Test
  void aWebhookCommittedDuringTheOutageReachesTheDeliveryQueueAfterIt() throws IOException {
    tenant =
        tenants
            .create(
                new NewTenant(
                    "outage-webhook", null, "http://hooks.test/in", null, Map.of(), Map.of()))
            .tenant()
            .tenantId();

    PROXY.disable();
    String ledger;
    try {
      ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
      await()
          .atMost(Duration.ofSeconds(20))
          .untilAsserted(() -> assertThat(webhookAttempts(ledger)).isGreaterThanOrEqualTo(1));
    } finally {
      PROXY.enable();
    }

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(
                    redisson
                        .<String, String>getStream(
                            RedisKeys.Global.webhookStream(), StringCodec.INSTANCE)
                        .range(
                            StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
                        .values())
                .anySatisfy(entry -> {
                  assertThat(entry)
                      .containsEntry(WebhookStream.TENANT_ID, tenant)
                      .containsEntry(WebhookStream.EVENT, "ledger.created")
                      .containsEntry(WebhookStream.ATTEMPT, "1");
                  assertThat(entry.get(WebhookStream.BODY))
                      .startsWith("{\"event\":\"ledger.created\",\"data\":{")
                      .contains("\"ledger_id\":\"" + ledger + "\"");
                }));
  }

  private int webhookAttempts(String ledgerId) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT attempts FROM ledger.outbox_events WHERE tenant_id = ?"
                    + " AND event_type = 'WEBHOOK' AND aggregate_id = ?")) {
      ps.setString(1, tenant);
      ps.setString(2, ledgerId);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? rs.getInt(1) : 0;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private Map<String, Object> event(String parentId) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT status, attempts, last_error FROM ledger.outbox_events"
                    + " WHERE tenant_id = ? AND payload->>'parent_transaction_id' = ?")) {
      ps.setString(1, tenant);
      ps.setString(2, parentId);
      try (ResultSet rs = ps.executeQuery()) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (rs.next()) {
          row.put("status", rs.getString("status"));
          row.put("attempts", rs.getInt("attempts"));
          row.put("last_error", rs.getString("last_error"));
        }
        return row;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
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

  private String balance(String ledger) {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }
}
