package com.jblink.ledger.persistence.config;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Two transaction managers: the primary one runs as {@code ledger_app} under RLS and binds the
 * tenant at the start of every transaction (07 §2); {@link AdminDatabase#TRANSACTION_MANAGER} runs
 * as {@code ledger_admin} for the platform-admin tenant API (07 §1).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AdminDataSourceProperties.class)
public class PersistenceConfiguration {

  @Bean
  @Primary
  PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
    return new TenantBindingJpaTransactionManager(entityManagerFactory);
  }

  @Bean
  AdminDatabase adminDatabase(AdminDataSourceProperties properties, Environment environment) {
    String url = properties.url();
    if (url == null || url.isBlank()) {
      url = environment.getProperty("spring.datasource.url", "");
    }
    return new AdminDatabase(url, properties);
  }

  @Bean(AdminDatabase.TRANSACTION_MANAGER)
  PlatformTransactionManager adminTransactionManager(AdminDatabase adminDatabase) {
    return new JdbcTransactionManager(adminDatabase.dataSource());
  }
}
