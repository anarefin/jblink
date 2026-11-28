package com.jblink.ledger.service.config;

import com.jblink.ledger.service.KeyProvider;
import com.jblink.ledger.service.impl.LocalKeyProvider;
import java.security.SecureRandom;
import java.util.Objects;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * The {@code local} key provider (07 §8), registered when {@code ledger.tokenization.provider} is
 * {@code local} (the default) and a secret is set. The {@code aws-kms} provider lives in
 * ledger-integration, next to the AWS SDK.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TokenizationProperties.class)
public class TokenizationConfiguration {

  @Bean
  @Conditional(LocalSecretConfigured.class)
  KeyProvider localKeyProvider(TokenizationProperties properties) {
    return LocalKeyProvider.fromSecret(
        Objects.requireNonNull(properties.localSecret(), "local-secret"), new SecureRandom());
  }

  /** {@code provider=local} (or unset) and a non-blank {@code local-secret}. */
  static final class LocalSecretConfigured implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
      String provider = context.getEnvironment().getProperty("ledger.tokenization.provider");
      String secret = context.getEnvironment().getProperty("ledger.tokenization.local-secret");
      return (provider == null || provider.isBlank() || "local".equals(provider.trim()))
          && secret != null
          && !secret.isBlank();
    }
  }
}
