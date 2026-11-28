package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** 09 §1, A-10: defaults shipped in {@code application.yml}. */
class ApplicationDefaultsTest {

  @Test
  void serverPortDefaultsTo5001AndVirtualThreadsAreEnabled() throws IOException {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yml"));
    PropertySource<?> yaml = sources.getFirst();

    assertThat(String.valueOf(yaml.getProperty("server.port"))).isEqualTo("5001");
    assertThat(String.valueOf(yaml.getProperty("spring.threads.virtual.enabled")))
        .isEqualTo("true");
  }

  @Test
  void noConnectionDefaultsAreShippedSoTheyMustBeConfigured() throws IOException {
    PropertySource<?> yaml =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yml"))
            .getFirst();

    assertThat(yaml.getProperty("spring.datasource.url")).isNull();
    assertThat(yaml.getProperty("spring.data.redis.url")).isNull();
  }
}
