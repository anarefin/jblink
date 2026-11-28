package com.jblink.ledger.integration.account;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The account-number generator (ticket 30). The bean always exists; it answers {@code enabled()}
 * from {@code ledger.account-number-generation.enable-auto-generation}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AccountNumberGenerationProperties.class)
public class AccountNumberGenerationConfiguration {

  @Bean
  HttpAccountNumberGenerator accountNumberGenerator(
      ObjectProvider<RestClient.Builder> builders, AccountNumberGenerationProperties properties) {
    return new HttpAccountNumberGenerator(builders.getIfAvailable(RestClient::builder), properties);
  }
}
