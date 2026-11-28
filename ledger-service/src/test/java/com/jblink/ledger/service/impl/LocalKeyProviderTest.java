package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.service.KeyProvider;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 07 §8, 09 §1.1: the {@code local} key provider wraps tenant data keys with a 32-byte secret. */
class LocalKeyProviderTest {

  static final String SECRET = "12345678901234567890123456789012";
  static final byte[] DATA_KEY = new byte[32];

  static {
    new SecureRandom().nextBytes(DATA_KEY);
  }

  final KeyProvider provider = LocalKeyProvider.fromSecret(SECRET, new SecureRandom());

  @Test
  void aWrappedKeyUnwrapsForTheSameTenant() {
    String wrapped = provider.wrap(DATA_KEY, "tnt_a");

    assertThat(provider.name()).isEqualTo("local");
    assertThat(wrapped).doesNotContain(Base64.getEncoder().encodeToString(DATA_KEY));
    assertThat(provider.unwrap(wrapped, "tnt_a")).isEqualTo(DATA_KEY);
  }

  @Test
  void aWrappedKeyDoesNotUnwrapForAnotherTenant() {
    String wrapped = provider.wrap(DATA_KEY, "tnt_a");

    assertThatThrownBy(() -> provider.unwrap(wrapped, "tnt_b"))
        .isInstanceOf(KeyProvider.KeyUnavailableException.class);
  }

  @Test
  void aWrappedKeyDoesNotUnwrapUnderAnotherSecret() {
    String wrapped = provider.wrap(DATA_KEY, "tnt_a");
    KeyProvider other =
        LocalKeyProvider.fromSecret("abcdefghijabcdefghijabcdefghij12", new SecureRandom());

    assertThatThrownBy(() -> other.unwrap(wrapped, "tnt_a"))
        .isInstanceOf(KeyProvider.KeyUnavailableException.class);
  }

  @Test
  void aBase64SecretOf32BytesIsAcceptedToo() {
    String base64 = Base64.getEncoder().encodeToString(SECRET.getBytes(StandardCharsets.UTF_8));
    KeyProvider decoded = LocalKeyProvider.fromSecret(base64, new SecureRandom());

    assertThat(decoded.unwrap(provider.wrap(DATA_KEY, "t"), "t")).isEqualTo(DATA_KEY);
  }

  @ParameterizedTest
  @ValueSource(strings = {"short", "123456789012345678901234567890123"})
  void aSecretThatIsNot32BytesIsRefusedWithoutEchoingIt(String secret) {
    assertThatThrownBy(() -> LocalKeyProvider.fromSecret(secret, new SecureRandom()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining(secret);
  }
}
