package com.jblink.ledger.persistence.config;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The one transaction manager: it runs as {@code ledger_app} over the Boot-managed datasource and
 * binds the acting principal ({@code app.actor}) at the start of every transaction.
 */
@Configuration(proxyBeanMethods = false)
public class PersistenceConfiguration {

  @Bean
  @Primary
  PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
    return new ActorBindingJpaTransactionManager(entityManagerFactory);
  }
}
