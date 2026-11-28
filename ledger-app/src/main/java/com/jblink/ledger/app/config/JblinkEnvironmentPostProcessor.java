package com.jblink.ledger.app.config;

import com.jblink.ledger.common.util.GoDurations;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

/**
 * Maps legacy Jblink {@code JBLINK_*} environment variables onto Spring properties (09 §1.1), so a
 * Jblink {@code .env} file keeps working.
 *
 * <p>The mapped values sit directly below the OS environment: native names ({@code SERVER_PORT},
 * {@code SPRING_DATASOURCE_URL}, {@code LEDGER_…}), system properties and command-line arguments
 * win, while the mapped values still beat the defaults in {@code application.yml}. Values are never
 * logged. Later tickets add their own mappings here.
 */
public final class JblinkEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

  static final String PROPERTY_SOURCE_NAME = "jblinkLegacyEnvironment";

  private static final Pattern POSTGRES_DSN =
      Pattern.compile(
          "^postgres(?:ql)?://(?:(?<user>[^:@/]*)(?::(?<password>[^@/]*))?@)?"
              + "(?<host>[^:/?]+)(?::(?<port>\\d+))?/(?<database>[^?]+)(?<query>\\?.*)?$");

  @Override
  public int getOrder() {
    return ConfigDataEnvironmentPostProcessor.ORDER + 1;
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    Map<String, Object> mapped = new LinkedHashMap<>();
    String port = environment.getProperty("JBLINK_SERVER_PORT");
    if (port != null && !port.isBlank()) {
      mapped.put("server.port", port.trim());
    }
    String dsn = environment.getProperty("JBLINK_DATA_SOURCE_DNS");
    if (dsn != null && !dsn.isBlank()) {
      mapDataSource(dsn.trim(), mapped);
    }
    String redis = environment.getProperty("JBLINK_REDIS_DNS");
    if (redis != null && !redis.isBlank()) {
      mapRedis(redis.trim(), mapped);
    }
    String secretKey = environment.getProperty("JBLINK_SERVER_SECRET_KEY");
    if (secretKey != null && !secretKey.isBlank()) {
      mapped.put("ledger.tenancy.bootstrap.master-key", secretKey.trim());
    }
    String secure = environment.getProperty("JBLINK_SERVER_SECURE");
    if (secure != null && !secure.isBlank()) {
      mapped.put("ledger.security.secure", secure.trim());
    }
    String bodyMb = environment.getProperty("JBLINK_SERVER_MAX_REQUEST_BODY_SIZE_MB");
    if (bodyMb != null && !bodyMb.isBlank()) {
      mapped.put(
          "ledger.http.max-request-body-size",
          megabytes("JBLINK_SERVER_MAX_REQUEST_BODY_SIZE_MB", bodyMb));
    }
    String uploadMb = environment.getProperty("JBLINK_SERVER_MAX_UPLOAD_SIZE_MB");
    if (uploadMb != null && !uploadMb.isBlank()) {
      String size = megabytes("JBLINK_SERVER_MAX_UPLOAD_SIZE_MB", uploadMb);
      mapped.put("spring.servlet.multipart.max-file-size", size);
      mapped.put("spring.servlet.multipart.max-request-size", size);
    }
    mapObservability(environment, mapped);
    mapRateLimit(environment, mapped);
    mapTransaction(environment, mapped);
    mapCoalescingAndHotLane(environment, mapped);
    mapBackpressure(environment, mapped);
    mapReconciliationUpload(environment, mapped);
    mapReconciliationRun(environment, mapped);
    mapWebhook(environment, mapped);
    mapTokenization(environment, mapped);
    mapHashChain(environment, mapped);
    mapBackup(environment, mapped);
    if (mapped.isEmpty()) {
      return;
    }
    MapPropertySource source = new MapPropertySource(PROPERTY_SOURCE_NAME, mapped);
    MutablePropertySources sources = environment.getPropertySources();
    if (sources.contains(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)) {
      sources.addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source);
    } else {
      sources.addLast(source);
    }
  }

  /** 09 §1.1: the transaction hash chain sealer (ticket 32, 03 §13). */
  private static void mapHashChain(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    for (Map.Entry<String, String> e :
        Map.of(
                "JBLINK_TRANSACTION_HASHCHAIN_ENABLED", "ledger.transaction.hashchain.enabled",
                "JBLINK_TRANSACTION_HASHCHAIN_BATCH_SIZE",
                    "ledger.transaction.hashchain.batch-size")
            .entrySet()) {
      String value = environment.getProperty(e.getKey());
      if (value != null && !value.isBlank()) {
        mapped.put(e.getValue(), value.trim());
      }
    }
    for (Map.Entry<String, String> e :
        Map.of(
                "JBLINK_TRANSACTION_HASHCHAIN_POLL_INTERVAL",
                    "ledger.transaction.hashchain.poll-interval",
                "JBLINK_TRANSACTION_HASHCHAIN_TRAILING_DELAY",
                    "ledger.transaction.hashchain.trailing-delay")
            .entrySet()) {
      String value = environment.getProperty(e.getKey());
      if (value != null && !value.isBlank()) {
        mapped.put(e.getValue(), goDurationExact(e.getKey(), value.trim()).toMillis() + "ms");
      }
    }
  }

  /** 09 §1.1: the webhook delivery queue's consumers per worker (ticket 26). */
  private static void mapWebhook(ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String concurrency = environment.getProperty("JBLINK_QUEUE_WEBHOOK_CONCURRENCY");
    if (concurrency != null && !concurrency.isBlank()) {
      mapped.put("ledger.queue.webhook-concurrency", concurrency.trim());
    }
  }

  /**
   * Ruling 7, 09 §1.1: {@code JBLINK_TOKENIZATION_SECRET} is the {@code local} key provider's
   * 32-byte master key. It is not trimmed: Jblink uses the bytes as given.
   */
  private static void mapTokenization(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String secret = environment.getProperty("JBLINK_TOKENIZATION_SECRET");
    if (secret != null && !secret.isBlank()) {
      mapped.put("ledger.tokenization.local-secret", secret);
    }
  }

  /**
   * 09 §1.1: the backup directory and S3 target (ticket 39). An endpoint means an S3-compatible
   * store such as MinIO, which Jblink always addresses path-style. The AWS keys are not trimmed.
   */
  private static void mapBackup(ConfigurableEnvironment environment, Map<String, Object> mapped) {
    putTrimmed(environment, mapped, "JBLINK_BACKUP_DIR", "ledger.backup.dir");
    putTrimmed(environment, mapped, "JBLINK_S3_BUCKET_NAME", "ledger.backup.s3.bucket");
    putTrimmed(environment, mapped, "JBLINK_S3_REGION", "ledger.backup.s3.region");
    if (putTrimmed(environment, mapped, "JBLINK_S3_ENDPOINT", "ledger.backup.s3.endpoint")) {
      mapped.put("ledger.backup.s3.path-style", "true");
    }
    String keyId = environment.getProperty("JBLINK_AWS_ACCESS_KEY_ID");
    if (keyId != null && !keyId.isBlank()) {
      mapped.put("ledger.backup.s3.access-key-id", keyId);
    }
    String secret = environment.getProperty("JBLINK_AWS_SECRET_ACCESS_KEY");
    if (secret != null && !secret.isBlank()) {
      mapped.put("ledger.backup.s3.secret-access-key", secret);
    }
  }

  private static boolean putTrimmed(
      ConfigurableEnvironment environment,
      Map<String, Object> mapped,
      String variable,
      String property) {
    String value = environment.getProperty(variable);
    if (value == null || value.isBlank()) {
      return false;
    }
    mapped.put(property, value.trim());
    return true;
  }

  /** 09 §1.1: rate limits; Jblink's cleanup interval (seconds) becomes the idle-bucket expiry. */
  private static void mapRateLimit(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String rps = environment.getProperty("JBLINK_RATE_LIMIT_RPS");
    if (rps != null && !rps.isBlank()) {
      mapped.put("ledger.rate-limit.rps", rps.trim());
    }
    String burst = environment.getProperty("JBLINK_RATE_LIMIT_BURST");
    if (burst != null && !burst.isBlank()) {
      mapped.put("ledger.rate-limit.burst", burst.trim());
    }
    String cleanup = environment.getProperty("JBLINK_RATE_LIMIT_CLEANUP_INTERVAL_SEC");
    if (cleanup != null && !cleanup.isBlank()) {
      mapped.put("ledger.rate-limit.bucket-expiry", cleanup.trim() + "s");
    }
  }

  /**
   * 09 §1.1: the balance-lock wait and lease (04 §2), and the worker-path queued-debit check (the
   * sync path always checks, D-14).
   */
  private static void mapTransaction(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String queuedChecks = environment.getProperty("JBLINK_TRANSACTION_ENABLE_QUEUED_CHECKS");
    if (queuedChecks != null && !queuedChecks.isBlank()) {
      mapped.put("ledger.transaction.enable-queued-checks", queuedChecks.trim());
    }
    for (Map.Entry<String, String> e :
        Map.of(
                "JBLINK_TRANSACTION_LOCK_DURATION", "ledger.transaction.lock-duration",
                "JBLINK_TRANSACTION_LOCK_WAIT_TIMEOUT", "ledger.transaction.lock-wait-timeout")
            .entrySet()) {
      String value = environment.getProperty(e.getKey());
      if (value != null && !value.isBlank()) {
        mapped.put(e.getValue(), goDuration(e.getKey(), value.trim()).toMillis() + "ms");
      }
    }
  }

  /** 09 §1.1, ticket 19: coalescing (04 §3.5) and the hot-pair lane (04 §3.6, ruling 8). */
  private static void mapCoalescingAndHotLane(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    for (Map.Entry<String, String> e :
        Map.of(
                "JBLINK_TRANSACTION_ENABLE_COALESCING", "ledger.transaction.enable-coalescing",
                "JBLINK_TRANSACTION_BATCH_SIZE", "ledger.transaction.batch-size",
                "JBLINK_TRANSACTION_DISABLE_BATCH_REFERENCE_CHECK",
                    "ledger.transaction.disable-batch-reference-check",
                "JBLINK_QUEUE_ENABLE_HOT_LANE", "ledger.queue.hot-lane.enabled",
                "JBLINK_QUEUE_HOT_QUEUE_NAME", "ledger.queue.hot-lane.queue-name",
                "JBLINK_QUEUE_HOT_QUEUE_CONCURRENCY", "ledger.queue.hot-lane.concurrency",
                "JBLINK_QUEUE_HOT_PAIR_LOCK_CONTENTION_THRESHOLD",
                    "ledger.queue.hot-lane.lock-contention-threshold")
            .entrySet()) {
      String value = environment.getProperty(e.getKey());
      if (value != null && !value.isBlank()) {
        mapped.put(e.getValue(), value.trim());
      }
    }
    String pairTtl = environment.getProperty("JBLINK_QUEUE_HOT_PAIR_TTL");
    if (pairTtl != null && !pairTtl.isBlank()) {
      mapped.put(
          "ledger.queue.hot-lane.pair-ttl",
          goDuration("JBLINK_QUEUE_HOT_PAIR_TTL", pairTtl.trim()).toMillis() + "ms");
    }
  }

  /** 09 §1.1: queue backpressure (04 §7). */
  private static void mapBackpressure(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    for (Map.Entry<String, String> e :
        Map.of(
                "JBLINK_QUEUE_ENABLE_BACKPRESSURE", "ledger.queue.backpressure.enabled",
                "JBLINK_QUEUE_BACKPRESSURE_MEMORY_PERCENT",
                    "ledger.queue.backpressure.memory-percent",
                "JBLINK_QUEUE_BACKPRESSURE_MAX_PENDING_TASKS",
                    "ledger.queue.backpressure.max-pending-tasks")
            .entrySet()) {
      String value = environment.getProperty(e.getKey());
      if (value != null && !value.isBlank()) {
        mapped.put(e.getValue(), value.trim());
      }
    }
    String interval = environment.getProperty("JBLINK_QUEUE_BACKPRESSURE_CHECK_INTERVAL");
    if (interval != null && !interval.isBlank()) {
      try {
        mapped.put(
            "ledger.queue.backpressure.check-interval",
            GoDurations.parse(interval.trim()).toMillis() + "ms");
      } catch (IllegalArgumentException e) {
        throw new IllegalStateException(
            "JBLINK_QUEUE_BACKPRESSURE_CHECK_INTERVAL is not a duration: " + e.getMessage(), e);
      }
    }
  }

  /** 09 §1.1 reconciliation run settings (ticket 36); the delay is whole seconds as in Jblink. */
  private static void mapReconciliationRun(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String strategy = environment.getProperty("JBLINK_RECONCILIATION_DEFAULT_STRATEGY");
    if (strategy != null && !strategy.isBlank()) {
      mapped.put("ledger.reconciliation.default-strategy", strategy.strip());
    }
    String interval = environment.getProperty("JBLINK_RECONCILIATION_PROGRESS_INTERVAL");
    if (interval != null && !interval.isBlank()) {
      mapped.put("ledger.reconciliation.progress-interval", interval.strip());
    }
    String retries = environment.getProperty("JBLINK_RECONCILIATION_MAX_RETRIES");
    if (retries != null && !retries.isBlank()) {
      mapped.put("ledger.reconciliation.max-retries", retries.strip());
    }
    String delay = environment.getProperty("JBLINK_RECONCILIATION_RETRY_DELAY");
    if (delay != null && !delay.isBlank()) {
      String d = delay.strip();
      mapped.put("ledger.reconciliation.retry-delay", d.matches("\\d+") ? d + "s" : d);
    }
  }

  /** 09 §1.1, ticket 35: the URL-upload whitelist (comma-separated) and timeout (seconds). */
  private static void mapReconciliationUpload(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String whitelist = environment.getProperty("JBLINK_UPLOAD_DOMAIN_WHITELIST");
    if (whitelist != null && !whitelist.isBlank()) {
      mapped.put(
          "ledger.reconciliation.upload-domain-whitelist",
          String.join(
              ",",
              Arrays.stream(whitelist.split(","))
                  .map(String::strip)
                  .filter(h -> !h.isEmpty())
                  .toList()));
    }
    String timeout = environment.getProperty("JBLINK_UPLOAD_URL_TIMEOUT_SEC");
    if (timeout != null && !timeout.isBlank()) {
      if (!timeout.strip().matches("\\d+")) {
        throw new IllegalStateException(
            "JBLINK_UPLOAD_URL_TIMEOUT_SEC must be a whole number of seconds");
      }
      mapped.put("ledger.reconciliation.upload-url-timeout", timeout.strip() + "s");
    }
  }

  private static final Pattern GO_DURATION_PART =
      Pattern.compile("(\\d+(?:\\.\\d+)?)(ns|us|µs|ms|s|m|h)");

  /**
   * A Go {@code time.Duration} string ({@code 1m30s}, {@code 500ms}); a bare number is seconds.
   * Like Jblink ({@code config.go:432}), a positive value below one second is taken as seconds.
   */
  static Duration goDuration(String name, String value) {
    Duration duration = goDurationExact(name, value);
    if (duration.isPositive() && duration.compareTo(Duration.ofSeconds(1)) < 0) {
      duration = Duration.ofSeconds(duration.toNanos());
    }
    return duration;
  }

  /**
   * A Go {@code time.Duration} string as written ({@code 500ms} stays 500 ms); a bare number is
   * seconds.
   */
  static Duration goDurationExact(String name, String value) {
    BigDecimal nanos;
    if (value.matches("\\d+")) {
      nanos = new BigDecimal(value).movePointRight(9);
    } else {
      Matcher m = GO_DURATION_PART.matcher(value);
      nanos = BigDecimal.ZERO;
      int end = 0;
      while (m.find() && m.start() == end) {
        BigDecimal unit =
            switch (m.group(2)) {
              case "ns" -> BigDecimal.ONE;
              case "us", "µs" -> BigDecimal.valueOf(1_000L);
              case "ms" -> BigDecimal.valueOf(1_000_000L);
              case "s" -> BigDecimal.valueOf(1_000_000_000L);
              case "m" -> BigDecimal.valueOf(60_000_000_000L);
              default -> BigDecimal.valueOf(3_600_000_000_000L);
            };
        nanos = nanos.add(new BigDecimal(m.group(1)).multiply(unit));
        end = m.end();
      }
      if (end == 0 || end != value.length()) {
        throw new IllegalArgumentException(
            name + " must be a duration such as 3s, 500ms or 5m (got an unparseable value)");
      }
    }
    return Duration.ofNanos(nanos.longValue());
  }

  private static void mapDataSource(String dsn, Map<String, Object> mapped) {
    Matcher m = POSTGRES_DSN.matcher(dsn);
    if (!m.matches()) {
      // Never echo the DSN: it carries the password.
      throw new IllegalArgumentException(
          "JBLINK_DATA_SOURCE_DNS must be a postgres:// DSN"
              + " (postgres://user:password@host:port/database)");
    }
    String port = m.group("port") == null ? "5432" : m.group("port");
    String query = m.group("query") == null ? "" : m.group("query");
    mapped.put(
        "spring.datasource.url",
        "jdbc:postgresql://" + m.group("host") + ":" + port + "/" + m.group("database") + query);
    putDecoded(mapped, "spring.datasource.username", m.group("user"));
    putDecoded(mapped, "spring.datasource.password", m.group("password"));
  }

  /**
   * 09 §1.1: the metrics token, OTLP export ({@code JBLINK_ENABLE_OBSERVABILITY}; the spec's {@code
   * management.tracing.enabled} is gone in Boot 4 and is honoured here under its old name) to the
   * OTLP/HTTP base URL {@code JBLINK_MONITORING_DSN}, and the Typesense address.
   */
  private static void mapObservability(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String token = environment.getProperty("JBLINK_METRICS_BEARER_TOKEN");
    if (token != null && !token.isBlank()) {
      mapped.put("ledger.security.metrics-bearer-token", token.trim());
    }
    String observability = environment.getProperty("JBLINK_ENABLE_OBSERVABILITY");
    if (observability == null || observability.isBlank()) {
      observability = environment.getProperty("management.tracing.enabled");
    }
    if (observability != null && !observability.isBlank()) {
      mapped.put("management.tracing.export.otlp.enabled", observability.trim());
      mapped.put("management.otlp.metrics.export.enabled", observability.trim());
    }
    String dsn = environment.getProperty("JBLINK_MONITORING_DSN");
    if (dsn != null && !dsn.isBlank()) {
      String base = dsn.trim().replaceAll("/+$", "");
      if (!base.contains("://")) {
        base = "http://" + base;
      }
      mapped.put("management.opentelemetry.tracing.export.otlp.endpoint", base + "/v1/traces");
      mapped.put("management.otlp.metrics.export.url", base + "/v1/metrics");
    }
    String typesense = environment.getProperty("JBLINK_TYPESENSE_DNS");
    if (typesense != null && !typesense.isBlank()) {
      mapped.put("ledger.search.typesense.url", typesense.trim());
    }
    mapSearch(environment, mapped);
  }

  /** 09 §1.1: the Typesense key and backpressure interval (ticket 33). */
  private static void mapSearch(ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String key = environment.getProperty("JBLINK_TYPESENSE_KEY");
    if (key != null && !key.isBlank()) {
      mapped.put("ledger.search.typesense.api-key", key.trim());
    }
    String interval = environment.getProperty("JBLINK_TYPESENSE_BACKPRESSURE_RETRY_INTERVAL");
    if (interval != null && !interval.isBlank()) {
      mapped.put(
          "ledger.search.backpressure-retry-interval",
          goDuration("JBLINK_TYPESENSE_BACKPRESSURE_RETRY_INTERVAL", interval.trim()).toMillis()
              + "ms");
    }
  }

  private static void mapRedis(String value, Map<String, Object> mapped) {
    List<String> addresses =
        Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    if (addresses.size() > 1) {
      mapped.put("spring.data.redis.cluster.nodes", String.join(",", addresses));
    } else if (addresses.size() == 1) {
      String address = addresses.getFirst();
      mapped.put("spring.data.redis.url", address.contains("://") ? address : "redis://" + address);
    }
  }

  /** Jblink sizes are whole megabytes; Spring's {@code DataSize} reads {@code "<n>MB"}. */
  private static String megabytes(String variable, String raw) {
    String value = raw.trim();
    if (!value.matches("-?\\d{1,9}")) {
      throw new IllegalArgumentException(variable + " must be a whole number of megabytes");
    }
    return Integer.parseInt(value) + "MB";
  }

  private static void putDecoded(Map<String, Object> mapped, String key, @Nullable String raw) {
    if (raw != null && !raw.isEmpty()) {
      mapped.put(key, URLDecoder.decode(raw, StandardCharsets.UTF_8));
    }
  }
}
