package com.jblink.ledger.testsupport;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Loads no {@code application.yml} into a context booted from a {@link SliceTestApplication}.
 *
 * <p>The main {@code application.yml} configures the full ledger (for example, the readiness group
 * names the {@code outboxLag} health contributor that only the application module defines). A slice
 * context runs on the property defaults plus what its test sets, so it points {@code
 * spring.config.name} at a name that has no file. It runs before {@link
 * ConfigDataEnvironmentPostProcessor} reads that property.
 */
public final class SliceTestConfigIsolation implements EnvironmentPostProcessor, Ordered {

  static final String NO_CONFIG_FILE = "jblink-slice-test-no-config";

  @Override
  public int getOrder() {
    return ConfigDataEnvironmentPostProcessor.ORDER - 1;
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    boolean slice =
        application.getAllSources().stream()
            .filter(Class.class::isInstance)
            .map(Class.class::cast)
            .anyMatch(c ->
                MergedAnnotations.from(c, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY)
                    .isPresent(SliceTestApplication.class));
    if (slice) {
      environment
          .getPropertySources()
          .addFirst(
              new MapPropertySource(
                  "sliceTestConfigIsolation", Map.of("spring.config.name", NO_CONFIG_FILE)));
    }
  }
}
