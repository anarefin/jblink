package com.jblink.ledger.app.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.TimeZone;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.cfg.DateTimeFeature;

/**
 * API JSON rules (Jackson 3): snake_case names (API-2), RFC 3339 timestamps normalised to UTC with
 * {@code Z} (API-3), and decimals that never pass through {@code double} (AM-6). A date that is
 * unset is left out of every response rather than written as {@code null} or a zero time (Q17).
 */
@Configuration(proxyBeanMethods = false)
public class JsonConfiguration {

  private static final JsonInclude.Value OMIT_NULL =
      JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL);

  @Bean
  JsonMapperBuilderCustomizer ledgerJsonCustomizer() {
    return builder ->
        builder
            .withConfigOverride(Instant.class, o -> o.setIncludeAsProperty(OMIT_NULL))
            .withConfigOverride(OffsetDateTime.class, o -> o.setIncludeAsProperty(OMIT_NULL))
            .withConfigOverride(LocalDate.class, o -> o.setIncludeAsProperty(OMIT_NULL))
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .defaultTimeZone(TimeZone.getTimeZone("UTC"))
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DateTimeFeature.WRITE_DATES_WITH_CONTEXT_TIME_ZONE)
            .disable(DateTimeFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE);
  }
}
