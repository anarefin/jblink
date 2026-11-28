package com.jblink.ledger.app.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.tracing.otel.bridge.Slf4JEventListener;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Tracing and logging glue (09 §2). Spans are always created, so every log line of a request
 * carries {@code trace_id} and {@code span_id}; whether they leave the process is {@code
 * management.tracing.export.otlp.enabled} ({@code JBLINK_ENABLE_OBSERVABILITY}).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OutboxLagProperties.class)
public class ObservabilityConfiguration {

  public static final String TRACE_ID = "trace_id";
  public static final String SPAN_ID = "span_id";

  /** Replaces Boot's listener, which writes {@code traceId} / {@code spanId}, with 09 §2's keys. */
  @Bean
  Slf4JEventListener otelSlf4JEventListener() {
    return new Slf4JEventListener(TRACE_ID, SPAN_ID);
  }

  /** {@code typesense} joins readiness only when search is on (09 §2). */
  @Bean(TypesenseHealthIndicator.NAME)
  @ConditionalOnExpression("!'${ledger.search.typesense.url:}'.isBlank()")
  TypesenseHealthIndicator typesenseHealthIndicator(Environment environment) {
    return new TypesenseHealthIndicator(
        environment.getRequiredProperty(ReadinessGroupEnvironmentPostProcessor.TYPESENSE_URL));
  }

  /** Readiness member {@code outboxLag} (09 §2), from the {@code ledger.outbox.lag} timers. */
  @Bean(OutboxLagHealthIndicator.NAME)
  OutboxLagHealthIndicator outboxLagHealthIndicator(
      ObjectProvider<MeterRegistry> meters, OutboxLagProperties properties) {
    return new OutboxLagHealthIndicator(
        meters.getIfAvailable(() -> Metrics.globalRegistry), properties.lagThreshold());
  }
}
