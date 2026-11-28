package com.jblink.ledger.integration.kms;

import com.jblink.ledger.service.KeyProvider;
import com.jblink.ledger.service.config.TokenizationProperties;
import java.net.URI;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.KmsClientBuilder;

/**
 * Registers the {@code aws-kms} key provider when {@code ledger.tokenization.provider=aws-kms}.
 * Credentials come from the SDK's default chain; {@code key-id} is required.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ledger.tokenization.provider", havingValue = "aws-kms")
public class AwsKmsConfiguration {

  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  KmsClient tokenizationKmsClient(TokenizationProperties properties) {
    TokenizationProperties.AwsKms kms = properties.awsKms();
    KmsClientBuilder builder = KmsClient.builder();
    if (kms.region() != null && !kms.region().isBlank()) {
      builder.region(Region.of(kms.region().trim()));
    }
    if (kms.endpoint() != null && !kms.endpoint().isBlank()) {
      builder.endpointOverride(URI.create(kms.endpoint().trim()));
    }
    return builder.build();
  }

  @Bean
  KeyProvider awsKmsKeyProvider(KmsClient kms, TokenizationProperties properties) {
    String keyId = properties.awsKms().keyId();
    if (keyId == null || keyId.isBlank()) {
      throw new IllegalStateException(
          "ledger.tokenization.aws-kms.key-id is required when ledger.tokenization.provider=aws-kms");
    }
    return new AwsKmsKeyProvider(kms, keyId.trim());
  }
}
