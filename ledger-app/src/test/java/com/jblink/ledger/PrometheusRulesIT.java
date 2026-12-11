package com.jblink.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.utility.MountableFile;

/**
 * Jledger 18 (D-118.1): the alert rules in {@code ops/prometheus/alerts.yml} are valid, every rule
 * has a summary and a runbook, and every alert has a case in {@code alerts.test.yml} that {@code
 * promtool test rules} (same image as compose) passes.
 */
class PrometheusRulesIT {

  static final Path RULES = Path.of("..", "ops", "prometheus");
  static final String IMAGE = "prom/prometheus:v3.7.3";

  @Test
  void everyAlertHasASummaryARunbookAndARuleTest() throws IOException {
    List<String> alerts = new ArrayList<>();
    Map<String, Object> rules = load("alerts.yml");
    for (Object g : (List<?>) rules.get("groups")) {
      for (Object r : (List<?>) ((Map<?, ?>) g).get("rules")) {
        Map<?, ?> rule = (Map<?, ?>) r;
        String name = (String) rule.get("alert");
        alerts.add(name);
        Map<?, ?> annotations = (Map<?, ?>) rule.get("annotations");
        assertThat(annotations).as(name).isNotNull();
        assertThat((String) annotations.get("summary")).as(name + " summary").isNotBlank();
        assertThat((String) annotations.get("runbook")).as(name + " runbook").isNotBlank();
      }
    }
    String tests = Files.readString(RULES.resolve("alerts.test.yml"));
    assertThat(alerts).isNotEmpty();
    for (String alert : alerts) {
      assertThat(tests).as("rule test for " + alert).contains("alertname: " + alert + "\n");
    }
  }

  @Test
  void promtoolChecksAndTestsTheRules() {
    try (GenericContainer<?> promtool =
        new GenericContainer<>(IMAGE)
            .withCopyFileToContainer(MountableFile.forHostPath(RULES), "/rules")
            .withCreateContainerCmdModifier(c -> c.withEntrypoint("/bin/sh"))
            .withCommand(
                "-c",
                "promtool check rules /rules/alerts.yml"
                    + " && promtool test rules /rules/alerts.test.yml")
            .withStartupCheckStrategy(
                new OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(2)))) {
      promtool.start();
      assertThat(promtool.getLogs()).contains("SUCCESS").doesNotContain("FAILED");
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> load(String file) throws IOException {
    return new org.yaml.snakeyaml.Yaml().load(Files.readString(RULES.resolve(file)));
  }
}
