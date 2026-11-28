package com.jblink.ledger.queue.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.redisnode.RedisNode;
import org.redisson.api.redisnode.RedisNodes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

/**
 * 04 §7 against a real Redis of its own: with {@code maxmemory} set at its current use, a queued
 * {@code POST /transactions} is refused with 503 {@code QUEUE_BACKPRESSURE} before anything is
 * persisted, and is accepted again once memory is available.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.backpressure.check-interval=100ms"
    })
@Import(QueueBackpressureIT.Meters.class)
class QueueBackpressureIT {

  static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

  static {
    LedgerContainers.startAndMigrate();
    REDIS.start();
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
        () -> "redis://%s:%d".formatted(REDIS.getHost(), REDIS.getMappedPort(6379)));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @AfterAll
  static void stop() {
    REDIS.stop();
  }

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redisson;
  @Autowired MeterRegistry meters;

  String tenant = "";

  @AfterEach
  void unlimited() {
    node().setConfig("maxmemory", "0");
  }

  @Test
  void aLowMaxmemoryRefusesQueuedTransactionsWith503AndPersistsNothing() {
    tenant = tenants.create(NewTenant.named("backpressure", null)).tenant().tenantId();
    String ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    String src = balance(ledger);
    String dst = balance(ledger);

    String used = node().info(RedisNode.InfoSection.MEMORY).get("used_memory");
    node().setConfig("maxmemory", used);
    NewTransaction refused = queued(src, dst);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() ->
            assertThatThrownBy(() -> as(() -> transactions.record(queued(src, dst))))
                .isInstanceOf(ServiceUnavailableException.class));
    assertThatThrownBy(() -> as(() -> transactions.record(refused)))
        .isInstanceOfSatisfying(
            ServiceUnavailableException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE);
              assertThat(e.getMessage())
                  .isEqualTo("queue backpressure: redis memory or pending task limit reached");
            });
    assertThat(rows(refused.reference())).isZero();
    assertThat(
            meters
                .find(RedisQueueBackpressure.REJECTED_METRIC)
                .tag("queue", "ledger:q:txn")
                .tag("reason", "memory")
                .counter()
                .count())
        .isGreaterThanOrEqualTo(2);

    node().setConfig("maxmemory", "0");
    NewTransaction accepted = queued(src, dst);
    await()
        .atMost(Duration.ofSeconds(5))
        .ignoreExceptions()
        .untilAsserted(() ->
            assertThat(as(() -> transactions.record(accepted)).status())
                .isEqualTo(TransactionStatus.QUEUED));
    assertThat(rows(accepted.reference())).isEqualTo(1);
  }

  private RedisNode node() {
    return redisson.getRedisNodes(RedisNodes.SINGLE).getInstance();
  }

  private int rows(String reference) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM ledger.transactions WHERE reference = ?")) {
      ps.setString(1, reference);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static NewTransaction queued(String src, String dst) {
    return new NewTransaction(
        new BigDecimal("1"),
        null,
        100,
        "ref_" + UUID.randomUUID(),
        "backpressure",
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
