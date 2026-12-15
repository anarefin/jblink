package com.jblink.ledger.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class JsonConfigurationTest {

  record Sample(
      String balanceId, BigDecimal amount, OffsetDateTime createdAt, Instant effectiveDate) {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
          .withUserConfiguration(JsonConfiguration.class);

  @Test
  void writesSnakeCasePlainDecimalsAndUtcTimestamps() {
    runner.run(context -> {
      JsonMapper mapper = context.getBean(JsonMapper.class);
      Sample sample =
          new Sample(
              "bln_1",
              new BigDecimal("1E+3"),
              OffsetDateTime.of(2026, 1, 2, 15, 4, 5, 0, ZoneOffset.ofHours(6)),
              Instant.parse("2026-01-02T09:04:05Z"));

      assertThat(mapper.writeValueAsString(sample))
          .isEqualTo(
              "{\"balance_id\":\"bln_1\",\"amount\":1000,"
                  + "\"created_at\":\"2026-01-02T09:04:05Z\","
                  + "\"effective_date\":\"2026-01-02T09:04:05Z\"}");
    });
  }

  @Test
  void readsFloatsAsBigDecimalWithoutDoubleRounding() {
    runner.run(context -> {
      JsonMapper mapper = context.getBean(JsonMapper.class);

      Map<?, ?> parsed = mapper.readValue("{\"amount\":0.1234567890123456789}", Map.class);

      assertThat(parsed.get("amount")).isEqualTo(new BigDecimal("0.1234567890123456789"));
    });
  }

  @Test
  void acceptsAnyOffsetOnInput() {
    runner.run(context -> {
      JsonMapper mapper = context.getBean(JsonMapper.class);

      Sample parsed =
          mapper.readValue(
              "{\"balance_id\":\"b\",\"amount\":1,"
                  + "\"created_at\":\"2026-01-02T15:04:05+06:00\","
                  + "\"effective_date\":\"2026-01-02T15:04:05+06:00\"}",
              Sample.class);

      assertThat(parsed.effectiveDate()).isEqualTo(Instant.parse("2026-01-02T09:04:05Z"));
      assertThat(parsed.createdAt().toInstant()).isEqualTo(Instant.parse("2026-01-02T09:04:05Z"));
    });
  }
}
