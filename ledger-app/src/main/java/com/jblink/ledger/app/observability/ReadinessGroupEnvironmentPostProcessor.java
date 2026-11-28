package com.jblink.ledger.app.observability;

import com.jblink.ledger.app.config.JblinkEnvironmentPostProcessor;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Adds {@code typesense} to the readiness health group only when search is enabled ({@code
 * ledger.search.typesense.url} is set, 09 §2). Boot refuses a group member that does not exist, so
 * the member cannot simply be listed in {@code application.yml}. Runs after {@link
 * JblinkEnvironmentPostProcessor}, which maps {@code JBLINK_TYPESENSE_DNS}.
 */
public final class ReadinessGroupEnvironmentPostProcessor
    implements EnvironmentPostProcessor, Ordered {

  static final String INCLUDE = "management.endpoint.health.group.readiness.include";
  static final String TYPESENSE_URL = "ledger.search.typesense.url";

  @Override
  public int getOrder() {
    return new JblinkEnvironmentPostProcessor().getOrder() + 1;
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    String url = environment.getProperty(TYPESENSE_URL);
    if (url == null || url.isBlank()) {
      return;
    }
    String include = environment.getProperty(INCLUDE, "readinessState,db,redis,outboxLag");
    if (include.contains(TypesenseHealthIndicator.NAME)) {
      return;
    }
    environment
        .getPropertySources()
        .addFirst(
            new MapPropertySource(
                "ledgerReadinessGroup",
                Map.of(INCLUDE, include + "," + TypesenseHealthIndicator.NAME)));
  }
}
