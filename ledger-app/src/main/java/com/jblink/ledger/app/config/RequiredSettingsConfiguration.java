package com.jblink.ledger.app.config;

import com.jblink.ledger.security.config.LedgerSecurityProperties;
import org.springframework.beans.factory.BeanFactoryInitializer;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Binds and validates the start-up settings before any infrastructure bean is created, so a missing
 * datasource URL or Redis address fails with a configuration validation error (09 §1) instead of a
 * driver or connection error from whichever bean happens to start first. The caller list ({@code
 * ledger.security.callers}, ADR 0005) is bound here too, so a deployment that configures no caller
 * fails closed with that message.
 */
@Configuration(proxyBeanMethods = false)
public class RequiredSettingsConfiguration {

  @Bean
  static BeanFactoryInitializer<ListableBeanFactory> requiredSettingsValidator() {
    return beanFactory -> {
      beanFactory.getBean(LedgerProperties.class);
      beanFactory.getBean(DataSourceRequirement.class);
      beanFactory.getBean(RedisRequirement.class);
      beanFactory.getBean(LedgerSecurityProperties.class);
    };
  }
}
