package com.jblink.ledger.integration.kms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.service.KeyProvider;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.DecryptRequest;
import software.amazon.awssdk.services.kms.model.DecryptResponse;
import software.amazon.awssdk.services.kms.model.EncryptRequest;
import software.amazon.awssdk.services.kms.model.EncryptResponse;
import software.amazon.awssdk.services.kms.model.InvalidCiphertextException;
import software.amazon.awssdk.services.kms.model.KmsInternalException;

/** 07 §8: the {@code aws-kms} key provider against a stubbed KMS. */
class AwsKmsKeyProviderTest {

  static final String KEY_ID = "alias/ledger-tokenization";

  final StubKms kms = new StubKms();
  final KeyProvider provider = new AwsKmsKeyProvider(kms, KEY_ID);

  @Test
  void aDataKeyIsWrappedByTheConfiguredKmsKeyWithTheTenantAsEncryptionContext() {
    byte[] dataKey = randomKey();

    String wrapped = provider.wrap(dataKey, "tnt_a");

    assertThat(provider.name()).isEqualTo("aws-kms");
    assertThat(kms.encrypts)
        .singleElement()
        .satisfies(r -> {
          assertThat(r.keyId()).isEqualTo(KEY_ID);
          assertThat(r.encryptionContext()).isEqualTo(Map.of("tenant_id", "tnt_a"));
        });
    assertThat(provider.unwrap(wrapped, "tnt_a")).isEqualTo(dataKey);
    assertThat(kms.decrypts.getFirst().keyId()).isEqualTo(KEY_ID);
  }

  @Test
  void aWrappedKeyDoesNotUnwrapForAnotherTenant() {
    String wrapped = provider.wrap(randomKey(), "tnt_a");

    assertThatThrownBy(() -> provider.unwrap(wrapped, "tnt_b"))
        .isInstanceOf(KeyProvider.KeyUnavailableException.class);
  }

  @Test
  void aKmsFailureIsReportedAsAnUnavailableKey() {
    String wrapped = provider.wrap(randomKey(), "tnt_a");
    kms.failing = true;

    assertThatThrownBy(() -> provider.unwrap(wrapped, "tnt_a"))
        .isInstanceOf(KeyProvider.KeyUnavailableException.class);
    assertThatThrownBy(() -> provider.wrap(randomKey(), "tnt_a"))
        .isInstanceOf(KeyProvider.KeyUnavailableException.class);
  }

  @Test
  void theProviderIsRegisteredOnlyForAwsKms() {
    ApplicationContextRunner runner =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AwsKmsConfiguration.class))
            .withUserConfiguration(Properties.class)
            .withBean(KmsClient.class, () -> kms);

    runner.run(ctx -> assertThat(ctx).doesNotHaveBean(KeyProvider.class));
    runner
        .withPropertyValues(
            "ledger.tokenization.provider=aws-kms", "ledger.tokenization.aws-kms.key-id=" + KEY_ID)
        .run(ctx -> assertThat(ctx).hasSingleBean(KeyProvider.class));
    runner
        .withPropertyValues("ledger.tokenization.provider=aws-kms")
        .run(ctx -> assertThat(ctx).hasFailed());
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(com.jblink.ledger.service.config.TokenizationProperties.class)
  static class Properties {}

  private static byte[] randomKey() {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return key;
  }

  /** A KMS that keeps plaintexts in memory and enforces key id and encryption context. */
  static final class StubKms implements KmsClient {
    record Sealed(byte[] plaintext, String keyId, Map<String, String> context) {}

    final Map<String, Sealed> store = new ConcurrentHashMap<>();
    final List<EncryptRequest> encrypts = new CopyOnWriteArrayList<>();
    final List<DecryptRequest> decrypts = new CopyOnWriteArrayList<>();
    volatile boolean failing;

    @Override
    public EncryptResponse encrypt(EncryptRequest request) {
      if (failing) {
        throw KmsInternalException.builder().message("down").build();
      }
      encrypts.add(request);
      String blob = UUID.randomUUID().toString();
      store.put(
          blob,
          new Sealed(
              request.plaintext().asByteArray(), request.keyId(), request.encryptionContext()));
      return EncryptResponse.builder()
          .keyId(request.keyId())
          .ciphertextBlob(SdkBytes.fromUtf8String(blob))
          .build();
    }

    @Override
    public DecryptResponse decrypt(DecryptRequest request) {
      if (failing) {
        throw KmsInternalException.builder().message("down").build();
      }
      decrypts.add(request);
      Sealed sealed = store.get(request.ciphertextBlob().asUtf8String());
      if (sealed == null
          || !sealed.keyId().equals(request.keyId())
          || !sealed.context().equals(request.encryptionContext())) {
        throw InvalidCiphertextException.builder().message("invalid").build();
      }
      return DecryptResponse.builder()
          .keyId(sealed.keyId())
          .plaintext(SdkBytes.fromByteArray(sealed.plaintext()))
          .build();
    }

    @Override
    public String serviceName() {
      return "kms";
    }

    @Override
    public void close() {}
  }
}
