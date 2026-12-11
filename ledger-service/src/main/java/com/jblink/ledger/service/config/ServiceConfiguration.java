package com.jblink.ledger.service.config;

import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.UuidV7IdGenerator;
import java.security.SecureRandom;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared service collaborators (10 §3: inject {@link Clock} and {@link IdGenerator}). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TransactionProperties.class)
public class ServiceConfiguration {

  @Bean
  @ConditionalOnMissingBean
  Clock ledgerClock() {
    return Clock.systemUTC();
  }

  @Bean
  @ConditionalOnMissingBean
  IdGenerator ledgerIdGenerator(Clock clock) {
    return new UuidV7IdGenerator(clock, new SecureRandom());
  }

  /**
   * The ledger's business timezone ({@value BusinessTimezone#PROPERTY}, {@code UTC} by default):
   * the day boundary of self-reconciliation and EOD snapshots. An unknown zone fails start-up.
   */
  @Bean
  @ConditionalOnMissingBean
  BusinessTimezone businessTimezone(
      @Value("${" + BusinessTimezone.PROPERTY + ":UTC}") String timezone) {
    return BusinessTimezone.of(timezone);
  }
}
