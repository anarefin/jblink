package com.jblink.ledger.app.config;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * A CLI run ({@code --ledger.command=...}, 09 §5) starts no web server, so a migrate job never
 * accepts traffic.
 */
public final class CommandModeEnvironmentPostProcessor
    implements EnvironmentPostProcessor, Ordered {

  @Override
  public int getOrder() {
    return ConfigDataEnvironmentPostProcessor.ORDER + 2;
  }

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    String command = environment.getProperty("ledger.command");
    if (command != null && !command.isBlank()) {
      environment
          .getPropertySources()
          .addFirst(
              new MapPropertySource(
                  "ledgerCommandMode",
                  Map.of(
                      "spring.main.web-application-type",
                      "none",
                      // nor consumes queued transactions (ticket 14)
                      "ledger.queue.worker.enabled",
                      "false")));
    }
  }
}
