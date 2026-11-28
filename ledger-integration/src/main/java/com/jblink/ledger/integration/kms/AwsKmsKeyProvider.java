package com.jblink.ledger.integration.kms;

import com.jblink.ledger.service.KeyProvider;
import java.util.Base64;
import java.util.Map;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.DecryptRequest;
import software.amazon.awssdk.services.kms.model.EncryptRequest;

/**
 * The {@code aws-kms} key provider (07 §8): tenant data keys are encrypted by a KMS key with {@code
 * {tenant_id: <id>}} as the encryption context, so KMS itself refuses to decrypt one tenant's key
 * for another. The wrapped form is the base64 ciphertext blob.
 */
public final class AwsKmsKeyProvider implements KeyProvider {

  public static final String NAME = "aws-kms";
  private static final String CONTEXT_KEY = "tenant_id";

  private final KmsClient kms;
  private final String keyId;

  public AwsKmsKeyProvider(KmsClient kms, String keyId) {
    this.kms = kms;
    this.keyId = keyId;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String wrap(byte[] dataKey, String tenantId) {
    try {
      byte[] blob =
          kms.encrypt(
                  EncryptRequest.builder()
                      .keyId(keyId)
                      .plaintext(SdkBytes.fromByteArray(dataKey))
                      .encryptionContext(Map.of(CONTEXT_KEY, tenantId))
                      .build())
              .ciphertextBlob()
              .asByteArray();
      return Base64.getEncoder().encodeToString(blob);
    } catch (SdkException e) {
      throw new KeyUnavailableException("KMS could not wrap the tenant data key", e);
    }
  }

  @Override
  public byte[] unwrap(String wrapped, String tenantId) {
    try {
      return kms.decrypt(
              DecryptRequest.builder()
                  .keyId(keyId)
                  .ciphertextBlob(SdkBytes.fromByteArray(Base64.getDecoder().decode(wrapped)))
                  .encryptionContext(Map.of(CONTEXT_KEY, tenantId))
                  .build())
          .plaintext()
          .asByteArray();
    } catch (SdkException | IllegalArgumentException e) {
      throw new KeyUnavailableException("KMS could not unwrap the tenant data key", e);
    }
  }
}
