package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.logging.impl.NoOpLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * Jledger ticket 09 (Q9, Phase 5 item 4): the DB and Redis pool, queue sizing and hash-chain
 * verify-interval variables, and the formally dropped variables (D-109.2).
 */
class JblinkEnvironmentSizingMappingTest {

  private final List<String> warnings = new ArrayList<>();

  private final JblinkEnvironmentPostProcessor processor =
      new JblinkEnvironmentPostProcessor(capturingWarnings());

  @ParameterizedTest(name = "{0}={1} -> {2}={3}")
  @CsvSource({
    // ADR 0005: the mTLS proxy addresses.
    "JBLINK_TRUSTED_PROXY_CIDRS, ' 172.29.0.10/32 ', ledger.security.trusted-proxy-cidrs, 172.29.0.10/32",
    // DB pool (Blnk BLNK_DATABASE_*): Hikari reads its timeouts as milliseconds.
    "JBLINK_DATABASE_MAX_OPEN_CONNS, 80, spring.datasource.hikari.maximum-pool-size, 80",
    "JBLINK_DATABASE_MAX_IDLE_CONNS, 10, spring.datasource.hikari.minimum-idle, 10",
    "JBLINK_DATABASE_CONN_MAX_LIFETIME, 45m, spring.datasource.hikari.max-lifetime, 2700000",
    "JBLINK_DATABASE_CONN_MAX_IDLE_TIME, 90s, spring.datasource.hikari.idle-timeout, 90000",
    "JBLINK_DATABASE_CONNECTION_TIMEOUT, 2s, spring.datasource.hikari.connection-timeout, 2000",
    // Redis pool (Blnk BLNK_REDIS_*), applied to Redisson by RedisPoolProperties.
    "JBLINK_REDIS_POOL_SIZE, 128, ledger.redis.pool.size, 128",
    "JBLINK_REDIS_MIN_IDLE_CONNS, 16, ledger.redis.pool.min-idle, 16",
    "JBLINK_REDIS_CONN_MAX_IDLE_TIME, 2m, ledger.redis.pool.idle-timeout, 120000ms",
    // Queue sizing (Blnk BLNK_QUEUE_*, plus Jblink's own worker settings).
    "JBLINK_QUEUE_NUMBER_OF_QUEUES, 32, ledger.queue.number-of-queues, 32",
    "JBLINK_QUEUE_TRANSACTION_WORKER_CONCURRENCY, 8, ledger.queue.inflight-workers, 8",
    "JBLINK_QUEUE_MAX_RETRY_ATTEMPTS, 7, ledger.queue.max-retry-attempts, 7",
    "JBLINK_QUEUE_INSUFFICIENT_FUND_RETRIES, true, ledger.queue.insufficient-fund-retries, true",
    "JBLINK_QUEUE_REJECT_LOCK_CONTENTION_IMMEDIATELY, true,"
        + " ledger.queue.reject-lock-contention-immediately, true",
    "JBLINK_QUEUE_WORKER_ENABLED, true, ledger.queue.worker.enabled, true",
    "JBLINK_QUEUE_WORKER_VISIBILITY_TIMEOUT, 1m, ledger.queue.worker.visibility-timeout, 60000ms",
    "JBLINK_QUEUE_DELAYED_BATCH_SIZE, 250, ledger.queue.delayed.batch-size, 250",
    "JBLINK_QUEUE_MONITOR_CONCURRENCY, 64, ledger.queue.monitor.concurrency, 64",
    // 04 §9: the queued save slots per process and the wait for one.
    "JBLINK_QUEUE_MAX_CONCURRENT_SAVES, 40, ledger.queue.max-concurrent-saves, 40",
    "JBLINK_QUEUE_SAVE_WAIT_TIMEOUT, 500ms, ledger.queue.save-wait-timeout, 500ms",
    "JBLINK_QUEUE_SAVE_WAIT_TIMEOUT, 2, ledger.queue.save-wait-timeout, 2000ms",
    "JBLINK_OUTBOX_BATCH_SIZE, 200, ledger.outbox.batch-size, 200",
    "JBLINK_RECONCILIATION_WORKERS, 2, ledger.reconciliation.workers, 2",
    // Ticket 07 (D-107) added the verify interval without a variable.
    "JBLINK_TRANSACTION_HASHCHAIN_VERIFY_INTERVAL, 30m,"
        + " ledger.transaction.hashchain.verify-interval, 1800000ms",
    "JBLINK_TRANSACTION_HASHCHAIN_VERIFY_INTERVAL, 0, ledger.transaction.hashchain.verify-interval,"
        + " 0ms",
    // Jledger 12 (D-112.1): the self-reconciliation schedule, e.g. every minute for demos.
    "JBLINK_SELF_RECON_CRON, ' 0 * * * * * ', ledger.self-recon.cron, '0 * * * * *'",
    "JBLINK_SELF_RECON_ENABLED, false, ledger.self-recon.enabled, false",
    "JBLINK_SELF_RECON_TICK, 5s, ledger.self-recon.tick, 5000ms",
  })
  void mapsEachVariableOntoItsSpringProperty(
      String variable, String value, String property, String expected) {
    StandardEnvironment env = environment(Map.of(variable, value));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty(property)).isEqualTo(expected);
  }

  @Test
  void anUnparseableDurationNamesTheVariableAndFailsStartUp() {
    StandardEnvironment env = environment(Map.of("JBLINK_DATABASE_CONN_MAX_LIFETIME", "forever"));

    assertThatThrownBy(() -> processor.postProcessEnvironment(env, new SpringApplication()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("JBLINK_DATABASE_CONN_MAX_LIFETIME");
  }

  @Test
  void aNonNumericPoolSizeNamesTheVariableAndFailsStartUp() {
    StandardEnvironment env = environment(Map.of("JBLINK_REDIS_POOL_SIZE", "lots"));

    assertThatThrownBy(() -> processor.postProcessEnvironment(env, new SpringApplication()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("JBLINK_REDIS_POOL_SIZE");
  }

  @Test
  void droppedVariablesAreIgnoredWithOneWarningNamingThem() {
    StandardEnvironment env =
        environment(
            Map.of(
                "JBLINK_SLACK_WEBHOOK_URL", "https://hooks.slack.example/T0",
                "JBLINK_CLOUD_DSN", "https://key@cloud.example/1",
                "JBLINK_SERVER_SSL", "true",
                "JBLINK_ENABLE_TELEMETRY", "true"));
    int before = env.getPropertySources().size();

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getPropertySources().size()).isEqualTo(before);
    assertThat(warnings).hasSize(1);
    assertThat(warnings.getFirst())
        .contains(
            "JBLINK_CLOUD_DSN",
            "JBLINK_ENABLE_TELEMETRY",
            "JBLINK_SERVER_SSL",
            "JBLINK_SLACK_WEBHOOK_URL",
            "D-109.2")
        .doesNotContain("hooks.slack.example");
  }

  // ADR 0005: the removed credential, gateway and tenancy variables are ignored, with a WARN.
  @Test
  void removedAuthVariablesAreIgnoredWithOneWarningNamingThem() {
    StandardEnvironment env =
        environment(
            Map.of(
                "JBLINK_SERVER_SECRET_KEY", "secret-value-1",
                "JBLINK_AUTH_MODE", "gateway",
                "JBLINK_GATEWAY_SHARED_SECRET", "secret-value-2"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.security.auth-mode")).isNull();
    assertThat(env.getProperty("ledger.security.gateway-shared-secret")).isNull();
    assertThat(warnings).hasSize(1);
    assertThat(warnings.getFirst())
        .contains(
            "JBLINK_AUTH_MODE", "JBLINK_GATEWAY_SHARED_SECRET", "JBLINK_SERVER_SECRET_KEY", "mTLS")
        .doesNotContain("secret-value");
  }

  @Test
  void noWarningWhenNoDroppedVariableIsSet() {
    processor.postProcessEnvironment(
        environment(Map.of("JBLINK_SERVER_PORT", "6001")), new SpringApplication());

    assertThat(warnings).isEmpty();
  }

  @Test
  void everyDroppedVariableIsListed() {
    assertThat(JblinkEnvironmentPostProcessor.DROPPED_VARIABLES)
        .containsExactlyInAnyOrder(
            "JBLINK_SLACK_WEBHOOK_URL",
            "JBLINK_CLOUD_DSN",
            "JBLINK_ENABLE_TELEMETRY",
            "JBLINK_SERVER_SSL",
            "JBLINK_SERVER_SSL_DOMAIN",
            "JBLINK_SERVER_SSL_EMAIL",
            "JBLINK_CERT_STORAGE_PATH",
            "JBLINK_REDIS_SKIP_TLS_VERIFY");
  }

  private DeferredLogFactory capturingWarnings() {
    return supplier ->
        new NoOpLog() {
          @Override
          public void warn(Object message) {
            warnings.add(String.valueOf(message));
          }
        };
  }

  private static StandardEnvironment environment(Map<String, String> variables) {
    StandardEnvironment env = new StandardEnvironment();
    Map<String, Object> source = new HashMap<>(variables);
    env.getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source));
    return env;
  }
}
