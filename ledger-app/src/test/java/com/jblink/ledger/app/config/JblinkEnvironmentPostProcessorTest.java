package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class BlnkEnvironmentPostProcessorTest {

  private final BlnkEnvironmentPostProcessor processor = new BlnkEnvironmentPostProcessor();

  @Test
  void mapsBlnkServerPortOntoServerPort() {
    StandardEnvironment env = environment(Map.of("BLNK_SERVER_PORT", "6001"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("server.port")).isEqualTo("6001");
  }

  @Test
  void mapsTheServerSecretKeyOntoTheBootstrapMasterKeyAndSecureFlag() {
    StandardEnvironment env =
        environment(
            Map.of("BLNK_SERVER_SECRET_KEY", "blnk-secret-key-1", "BLNK_SERVER_SECURE", "false"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.tenancy.bootstrap.master-key"))
        .isEqualTo("blnk-secret-key-1");
    assertThat(env.getProperty("ledger.security.secure")).isEqualTo("false");
  }

  @Test
  void mapsTheRateLimitVariables() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_RATE_LIMIT_RPS", "100",
                "BLNK_RATE_LIMIT_BURST", "10",
                "BLNK_RATE_LIMIT_CLEANUP_INTERVAL_SEC", "60"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.rate-limit.rps")).isEqualTo("100");
    assertThat(env.getProperty("ledger.rate-limit.burst")).isEqualTo("10");
    assertThat(env.getProperty("ledger.rate-limit.bucket-expiry")).isEqualTo("60s");
  }

  // 09 §1.1: Go durations (envconfig time.ParseDuration) become Spring durations.
  @Test
  void mapsTheTransactionLockSettings() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_TRANSACTION_LOCK_DURATION", "1m30s",
                "BLNK_TRANSACTION_LOCK_WAIT_TIMEOUT", "1500ms"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.transaction.lock-duration")).isEqualTo("90000ms");
    assertThat(env.getProperty("ledger.transaction.lock-wait-timeout")).isEqualTo("1500ms");
  }

  // Blnk config.go:432: a value below one second is read as seconds (a bare 12 means 12s).
  @Test
  void aTransactionLockValueWithoutUnitOrBelowOneSecondMeansSeconds() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_TRANSACTION_LOCK_DURATION", "300",
                "BLNK_TRANSACTION_LOCK_WAIT_TIMEOUT", "12ns"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.transaction.lock-duration")).isEqualTo("300000ms");
    assertThat(env.getProperty("ledger.transaction.lock-wait-timeout")).isEqualTo("12000ms");
  }

  // 09 §1.1 (ticket 32): the hash chain sealer; Go durations become milliseconds.
  @Test
  void mapsTheHashChainSettings() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_TRANSACTION_HASHCHAIN_ENABLED", " true ",
                "BLNK_TRANSACTION_HASHCHAIN_POLL_INTERVAL", "2s",
                "BLNK_TRANSACTION_HASHCHAIN_BATCH_SIZE", "500",
                "BLNK_TRANSACTION_HASHCHAIN_TRAILING_DELAY", "1m"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.transaction.hashchain.enabled")).isEqualTo("true");
    assertThat(env.getProperty("ledger.transaction.hashchain.poll-interval")).isEqualTo("2000ms");
    assertThat(env.getProperty("ledger.transaction.hashchain.batch-size")).isEqualTo("500");
    assertThat(env.getProperty("ledger.transaction.hashchain.trailing-delay")).isEqualTo("60000ms");
  }

  @Test
  void mapsTheQueuedChecksFlag() {
    StandardEnvironment env =
        environment(Map.of("BLNK_TRANSACTION_ENABLE_QUEUED_CHECKS", " true "));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.transaction.enable-queued-checks")).isEqualTo("true");
  }

  // 09 §1.1, ticket 19: coalescing and the hot-pair lane (ruling 8); the pair TTL is a Go duration.
  @Test
  void mapsTheCoalescingAndHotLaneSettings() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_TRANSACTION_ENABLE_COALESCING", "false",
                "BLNK_TRANSACTION_BATCH_SIZE", "250",
                "BLNK_TRANSACTION_DISABLE_BATCH_REFERENCE_CHECK", "true",
                "BLNK_QUEUE_ENABLE_HOT_LANE", "true",
                "BLNK_QUEUE_HOT_QUEUE_NAME", "ledger:q:txn:hot",
                "BLNK_QUEUE_HOT_QUEUE_CONCURRENCY", "1",
                "BLNK_QUEUE_HOT_PAIR_TTL", "1m30s",
                "BLNK_QUEUE_HOT_PAIR_LOCK_CONTENTION_THRESHOLD", "4"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.transaction.enable-coalescing")).isEqualTo("false");
    assertThat(env.getProperty("ledger.transaction.batch-size")).isEqualTo("250");
    assertThat(env.getProperty("ledger.transaction.disable-batch-reference-check"))
        .isEqualTo("true");
    assertThat(env.getProperty("ledger.queue.hot-lane.enabled")).isEqualTo("true");
    assertThat(env.getProperty("ledger.queue.hot-lane.queue-name")).isEqualTo("ledger:q:txn:hot");
    assertThat(env.getProperty("ledger.queue.hot-lane.concurrency")).isEqualTo("1");
    assertThat(env.getProperty("ledger.queue.hot-lane.pair-ttl")).isEqualTo("90000ms");
    assertThat(env.getProperty("ledger.queue.hot-lane.lock-contention-threshold")).isEqualTo("4");
  }

  @Test
  void anUnparseableTransactionLockValueFailsStartUp() {
    StandardEnvironment env = environment(Map.of("BLNK_TRANSACTION_LOCK_DURATION", "soon"));

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> processor.postProcessEnvironment(env, new SpringApplication()))
        .hasMessageContaining("BLNK_TRANSACTION_LOCK_DURATION");
  }

  @Test
  void splitsPostgresDsnIntoJdbcUrlAndCredentials() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_DATA_SOURCE_DNS",
                "postgres://ledger_app:p%40ss:word@db.internal:5433/blnk?sslmode=disable"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.datasource.url"))
        .isEqualTo("jdbc:postgresql://db.internal:5433/blnk?sslmode=disable");
    assertThat(env.getProperty("spring.datasource.username")).isEqualTo("ledger_app");
    assertThat(env.getProperty("spring.datasource.password")).isEqualTo("p@ss:word");
  }

  @Test
  void acceptsPostgresqlSchemeAndDefaultPort() {
    StandardEnvironment env =
        environment(Map.of("BLNK_DATA_SOURCE_DNS", "postgresql://u@localhost/blnk"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.datasource.url"))
        .isEqualTo("jdbc:postgresql://localhost:5432/blnk");
    assertThat(env.getProperty("spring.datasource.username")).isEqualTo("u");
    assertThat(env.containsProperty("spring.datasource.password")).isFalse();
  }

  @Test
  void rejectsANonPostgresDsnWithoutEchoingIt() {
    StandardEnvironment env =
        environment(Map.of("BLNK_DATA_SOURCE_DNS", "mysql://root:topsecret@db/blnk"));

    assertThatThrownBy(() -> processor.postProcessEnvironment(env, new SpringApplication()))
        .hasMessageContaining("BLNK_DATA_SOURCE_DNS")
        .hasMessageNotContaining("topsecret");
  }

  @Test
  void mapsBareRedisAddressOntoRedisUrl() {
    StandardEnvironment env = environment(Map.of("BLNK_REDIS_DNS", "redis:6379"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.data.redis.url")).isEqualTo("redis://redis:6379");
  }

  @Test
  void keepsRedisUrlWithSchemeAndTls() {
    StandardEnvironment env = environment(Map.of("BLNK_REDIS_DNS", "rediss://:pw@cache:6380/0"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.data.redis.url")).isEqualTo("rediss://:pw@cache:6380/0");
  }

  @Test
  void severalRedisAddressesBecomeClusterNodes() {
    StandardEnvironment env = environment(Map.of("BLNK_REDIS_DNS", "r1:6379, r2:6379"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.data.redis.cluster.nodes")).isEqualTo("r1:6379,r2:6379");
    assertThat(env.containsProperty("spring.data.redis.url")).isFalse();
  }

  @Test
  void nativeEnvironmentVariablesTakePrecedence() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_SERVER_PORT", "6001",
                "SERVER_PORT", "7001",
                "BLNK_REDIS_DNS", "legacy:6379",
                "SPRING_DATA_REDIS_URL", "redis://native:6379"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("server.port")).isEqualTo("7001");
    assertThat(env.getProperty("spring.data.redis.url")).isEqualTo("redis://native:6379");
  }

  @Test
  void blnkVariablesOverrideApplicationYamlDefaults() {
    StandardEnvironment env = environment(Map.of("BLNK_SERVER_PORT", "6001"));
    env.getPropertySources()
        .addLast(new MapPropertySource("application.yml", Map.of("server.port", "5001")));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("server.port")).isEqualTo("6001");
  }

  @Test
  void mapsMaxRequestBodySizeInMegabytes() {
    StandardEnvironment env = environment(Map.of("BLNK_SERVER_MAX_REQUEST_BODY_SIZE_MB", "10"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.http.max-request-body-size")).isEqualTo("10MB");
  }

  @Test
  void mapsMaxUploadSizeOntoTheMultipartLimits() {
    StandardEnvironment env = environment(Map.of("BLNK_SERVER_MAX_UPLOAD_SIZE_MB", " 512 "));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("spring.servlet.multipart.max-file-size")).isEqualTo("512MB");
    assertThat(env.getProperty("spring.servlet.multipart.max-request-size")).isEqualTo("512MB");
  }

  @Test
  void rejectsANonNumericSize() {
    StandardEnvironment env = environment(Map.of("BLNK_SERVER_MAX_UPLOAD_SIZE_MB", "lots"));

    assertThatThrownBy(() -> processor.postProcessEnvironment(env, new SpringApplication()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("BLNK_SERVER_MAX_UPLOAD_SIZE_MB");
  }

  @Test
  void mapsTheMetricsBearerToken() {
    StandardEnvironment env = environment(Map.of("BLNK_METRICS_BEARER_TOKEN", "scrape-token"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.security.metrics-bearer-token")).isEqualTo("scrape-token");
  }

  @Test
  void enableObservabilityTurnsOnOtlpExportToTheMonitoringDsn() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_ENABLE_OBSERVABILITY", "true",
                "BLNK_MONITORING_DSN", "http://otel-collector:4318/"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isEqualTo("true");
    assertThat(env.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("true");
    assertThat(env.getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
        .isEqualTo("http://otel-collector:4318/v1/traces");
    assertThat(env.getProperty("management.otlp.metrics.export.url"))
        .isEqualTo("http://otel-collector:4318/v1/metrics");
  }

  @Test
  void aMonitoringDsnWithoutASchemeIsHttp() {
    StandardEnvironment env = environment(Map.of("BLNK_MONITORING_DSN", "collector:4318"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
        .isEqualTo("http://collector:4318/v1/traces");
    assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isNull();
  }

  @Test
  void theSpecsManagementTracingEnabledNameAlsoTurnsOnTheExport() {
    StandardEnvironment env = environment(Map.of());
    env.getPropertySources()
        .addFirst(new MapPropertySource("test", Map.of("management.tracing.enabled", "true")));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isEqualTo("true");
  }

  @Test
  void mapsTheTypesenseAddress() {
    StandardEnvironment env = environment(Map.of("BLNK_TYPESENSE_DNS", "http://typesense:8108"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.search.typesense.url")).isEqualTo("http://typesense:8108");
  }

  // Ruling 7, 09 §1.1: the local key provider's 32-byte secret, kept byte for byte.
  @Test
  void mapsTheTokenizationSecret() {
    StandardEnvironment env =
        environment(Map.of("BLNK_TOKENIZATION_SECRET", "12345678901234567890123456789012"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.tokenization.local-secret"))
        .isEqualTo("12345678901234567890123456789012");
  }

  // 09 §1.1, ticket 39: BLNK_BACKUP_DIR, BLNK_S3_* and BLNK_AWS_* onto ledger.backup.*.
  @Test
  void mapsTheBackupDirectoryAndS3Variables() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_BACKUP_DIR", " /srv/backups ",
                "BLNK_S3_ENDPOINT", "http://minio:9000",
                "BLNK_S3_BUCKET_NAME", "ledger-backups",
                "BLNK_S3_REGION", "eu-west-1",
                "BLNK_AWS_ACCESS_KEY_ID", "AKIAEXAMPLE",
                "BLNK_AWS_SECRET_ACCESS_KEY", "secret/with+chars"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.backup.dir")).isEqualTo("/srv/backups");
    assertThat(env.getProperty("ledger.backup.s3.endpoint")).isEqualTo("http://minio:9000");
    // Blnk always addresses S3-compatible endpoints path-style.
    assertThat(env.getProperty("ledger.backup.s3.path-style")).isEqualTo("true");
    assertThat(env.getProperty("ledger.backup.s3.bucket")).isEqualTo("ledger-backups");
    assertThat(env.getProperty("ledger.backup.s3.region")).isEqualTo("eu-west-1");
    assertThat(env.getProperty("ledger.backup.s3.access-key-id")).isEqualTo("AKIAEXAMPLE");
    assertThat(env.getProperty("ledger.backup.s3.secret-access-key"))
        .isEqualTo("secret/with+chars");
  }

  @Test
  void anS3BucketWithoutAnEndpointKeepsVirtualHostedAddressing() {
    StandardEnvironment env = environment(Map.of("BLNK_S3_BUCKET_NAME", "ledger-backups"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.backup.s3.bucket")).isEqualTo("ledger-backups");
    assertThat(env.getProperty("ledger.backup.s3.path-style")).isNull();
  }

  @Test
  void mapsTheReconciliationUploadWhitelistAndTimeout() {
    StandardEnvironment env =
        environment(
            Map.of(
                "BLNK_UPLOAD_DOMAIN_WHITELIST", " files.example.com , bank.example.org ",
                "BLNK_UPLOAD_URL_TIMEOUT_SEC", "45"));

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getProperty("ledger.reconciliation.upload-domain-whitelist"))
        .isEqualTo("files.example.com,bank.example.org");
    assertThat(env.getProperty("ledger.reconciliation.upload-url-timeout")).isEqualTo("45s");
  }

  @Test
  void aNonNumericUploadTimeoutFailsStartUp() {
    StandardEnvironment env = environment(Map.of("BLNK_UPLOAD_URL_TIMEOUT_SEC", "soon"));

    assertThatThrownBy(() -> processor.postProcessEnvironment(env, new SpringApplication()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("BLNK_UPLOAD_URL_TIMEOUT_SEC");
  }

  @Test
  void addsNothingWhenNoBlnkVariablesAreSet() {
    StandardEnvironment env = environment(Map.of());
    int before = env.getPropertySources().size();

    processor.postProcessEnvironment(env, new SpringApplication());

    assertThat(env.getPropertySources().size()).isEqualTo(before);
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
