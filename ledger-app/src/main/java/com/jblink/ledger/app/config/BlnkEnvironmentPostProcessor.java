package com.jblink.ledger.app.config;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
 * Maps legacy Blnk {@code BLNK_*} environment variables onto Spring properties (09 §1.1), so a Blnk
 * {@code .env} file keeps working.
 *
 * <p>The mapped values sit directly below the OS environment: native names ({@code SERVER_PORT},
 * {@code SPRING_DATASOURCE_URL}, {@code LEDGER_…}), system properties and command-line arguments
 * win, while the mapped values still beat the defaults in {@code application.yml}. Values are never
 * logged. Later tickets add their own mappings here.
 */
public final class BlnkEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

  static final String PROPERTY_SOURCE_NAME = "blnkLegacyEnvironment";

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
    String port = environment.getProperty("BLNK_SERVER_PORT");
    if (port != null && !port.isBlank()) {
      mapped.put("server.port", port.trim());
    }
    String dsn = environment.getProperty("BLNK_DATA_SOURCE_DNS");
    if (dsn != null && !dsn.isBlank()) {
      mapDataSource(dsn.trim(), mapped);
    }
    String redis = environment.getProperty("BLNK_REDIS_DNS");
    if (redis != null && !redis.isBlank()) {
      mapRedis(redis.trim(), mapped);
    }
    String secretKey = environment.getProperty("BLNK_SERVER_SECRET_KEY");
    if (secretKey != null && !secretKey.isBlank()) {
      mapped.put("ledger.tenancy.bootstrap.master-key", secretKey.trim());
    }
    String secure = environment.getProperty("BLNK_SERVER_SECURE");
    if (secure != null && !secure.isBlank()) {
      mapped.put("ledger.security.secure", secure.trim());
    }
    String bodyMb = environment.getProperty("BLNK_SERVER_MAX_REQUEST_BODY_SIZE_MB");
    if (bodyMb != null && !bodyMb.isBlank()) {
      mapped.put(
          "ledger.http.max-request-body-size",
          megabytes("BLNK_SERVER_MAX_REQUEST_BODY_SIZE_MB", bodyMb));
    }
    String uploadMb = environment.getProperty("BLNK_SERVER_MAX_UPLOAD_SIZE_MB");
    if (uploadMb != null && !uploadMb.isBlank()) {
      String size = megabytes("BLNK_SERVER_MAX_UPLOAD_SIZE_MB", uploadMb);
      mapped.put("spring.servlet.multipart.max-file-size", size);
      mapped.put("spring.servlet.multipart.max-request-size", size);
    }
    mapObservability(environment, mapped);
    mapRateLimit(environment, mapped);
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

  /** 09 §1.1: rate limits; Blnk's cleanup interval (seconds) becomes the idle-bucket expiry. */
  private static void mapRateLimit(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String rps = environment.getProperty("BLNK_RATE_LIMIT_RPS");
    if (rps != null && !rps.isBlank()) {
      mapped.put("ledger.rate-limit.rps", rps.trim());
    }
    String burst = environment.getProperty("BLNK_RATE_LIMIT_BURST");
    if (burst != null && !burst.isBlank()) {
      mapped.put("ledger.rate-limit.burst", burst.trim());
    }
    String cleanup = environment.getProperty("BLNK_RATE_LIMIT_CLEANUP_INTERVAL_SEC");
    if (cleanup != null && !cleanup.isBlank()) {
      mapped.put("ledger.rate-limit.bucket-expiry", cleanup.trim() + "s");
    }
  }

  private static void mapDataSource(String dsn, Map<String, Object> mapped) {
    Matcher m = POSTGRES_DSN.matcher(dsn);
    if (!m.matches()) {
      // Never echo the DSN: it carries the password.
      throw new IllegalArgumentException(
          "BLNK_DATA_SOURCE_DNS must be a postgres:// DSN"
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
   * 09 §1.1: the metrics token, OTLP export ({@code BLNK_ENABLE_OBSERVABILITY}; the spec's {@code
   * management.tracing.enabled} is gone in Boot 4 and is honoured here under its old name) to the
   * OTLP/HTTP base URL {@code BLNK_MONITORING_DSN}, and the Typesense address.
   */
  private static void mapObservability(
      ConfigurableEnvironment environment, Map<String, Object> mapped) {
    String token = environment.getProperty("BLNK_METRICS_BEARER_TOKEN");
    if (token != null && !token.isBlank()) {
      mapped.put("ledger.security.metrics-bearer-token", token.trim());
    }
    String observability = environment.getProperty("BLNK_ENABLE_OBSERVABILITY");
    if (observability == null || observability.isBlank()) {
      observability = environment.getProperty("management.tracing.enabled");
    }
    if (observability != null && !observability.isBlank()) {
      mapped.put("management.tracing.export.otlp.enabled", observability.trim());
      mapped.put("management.otlp.metrics.export.enabled", observability.trim());
    }
    String dsn = environment.getProperty("BLNK_MONITORING_DSN");
    if (dsn != null && !dsn.isBlank()) {
      String base = dsn.trim().replaceAll("/+$", "");
      if (!base.contains("://")) {
        base = "http://" + base;
      }
      mapped.put("management.opentelemetry.tracing.export.otlp.endpoint", base + "/v1/traces");
      mapped.put("management.otlp.metrics.export.url", base + "/v1/metrics");
    }
    String typesense = environment.getProperty("BLNK_TYPESENSE_DNS");
    if (typesense != null && !typesense.isBlank()) {
      mapped.put("ledger.search.typesense.url", typesense.trim());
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

  /** Blnk sizes are whole megabytes; Spring's {@code DataSize} reads {@code "<n>MB"}. */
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
