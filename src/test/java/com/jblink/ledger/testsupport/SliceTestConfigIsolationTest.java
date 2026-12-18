package com.jblink.ledger.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.LedgerApplication;
import com.jblink.ledger.service.ServiceTestApplication;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class SliceTestConfigIsolationTest {

  private final SliceTestConfigIsolation processor = new SliceTestConfigIsolation();

  @Test
  void aSliceDoesNotExportOtlp() {
    StandardEnvironment env = new StandardEnvironment();

    processor.postProcessEnvironment(env, new SpringApplication(ServiceTestApplication.class));

    assertThat(env.getProperty("spring.config.name"))
        .isEqualTo(SliceTestConfigIsolation.NO_CONFIG_FILE);
    assertThat(env.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
    assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isEqualTo("false");
    assertThat(env.getProperty("management.logging.export.otlp.enabled")).isEqualTo("false");
  }

  @Test
  void aSliceTestPropertyCanStillTurnExportOn() {
    StandardEnvironment env = new StandardEnvironment();
    env.getPropertySources()
        .addFirst(
            new MapPropertySource(
                "test", Map.of("management.otlp.metrics.export.enabled", "true")));

    processor.postProcessEnvironment(env, new SpringApplication(ServiceTestApplication.class));

    assertThat(env.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("true");
  }

  @Test
  void theFullApplicationIsLeftAlone() {
    StandardEnvironment env = new StandardEnvironment();

    processor.postProcessEnvironment(env, new SpringApplication(LedgerApplication.class));

    assertThat(env.getProperty("management.otlp.metrics.export.enabled")).isNull();
    assertThat(env.getProperty("spring.config.name")).isNull();
  }
}
