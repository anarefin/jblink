package com.jblink.ledger.service.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code ledger.tokenization.*} (07 §8, 09 §1.1, ruling 7): which {@link
 * com.jblink.ledger.service.KeyProvider} wraps the per-tenant data keys. With the {@code local}
 * provider and no secret, tokenization is off and every tokenize call is 403 {@code
 * IDT_TOKENIZATION_DISABLED}.
 *
 * @param provider {@code local} (default) or {@code aws-kms}
 * @param localSecret {@code JBLINK_TOKENIZATION_SECRET}: 32 bytes, or base64 of 32 bytes
 * @param awsKms the {@code aws-kms} provider's key
 */
@Validated
@ConfigurationProperties("ledger.tokenization")
public record TokenizationProperties(
    @DefaultValue("local") @Pattern(regexp = "local|aws-kms") String provider,
    @Nullable String localSecret,
    @Valid @DefaultValue AwsKms awsKms) {

  /**
   * The {@code aws-kms} provider's settings.
   *
   * @param keyId the KMS key id, ARN or alias that wraps the data keys
   * @param region the AWS region; the SDK's default chain when unset
   * @param endpoint an endpoint override (LocalStack and similar)
   */
  public record AwsKms(
      @Nullable String keyId, @Nullable String region, @Nullable String endpoint) {}

  /** Never prints the secret. */
  @Override
  public String toString() {
    return "TokenizationProperties[provider="
        + provider
        + ", localSecretSet="
        + (localSecret != null && !localSecret.isBlank())
        + ", awsKms="
        + awsKms
        + "]";
  }
}
