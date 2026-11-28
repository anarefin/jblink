package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** 02 §2.1: {@code webhook_secret} is encrypted at rest (AES-256-GCM). */
class AtRestCipherTest {

  static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

  final AtRestCipher cipher = AtRestCipher.fromBase64Key(KEY, new SecureRandom());

  @Test
  void roundTripsAndNeverStoresThePlaintext() {
    String sealed = cipher.encrypt("whsec_123", "tnt_a");

    assertThat(sealed).startsWith("v1:").doesNotContain("whsec_123");
    assertThat(cipher.decrypt(sealed, "tnt_a")).isEqualTo("whsec_123");
  }

  @Test
  void usesAFreshNonceEachTime() {
    assertThat(cipher.encrypt("same", "tnt_a")).isNotEqualTo(cipher.encrypt("same", "tnt_a"));
  }

  @Test
  void aCiphertextIsBoundToItsTenant() {
    String sealed = cipher.encrypt("whsec_123", "tnt_a");

    assertThatThrownBy(() -> cipher.decrypt(sealed, "tnt_b"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectsKeysThatAreNot32Bytes() {
    String shortKey = Base64.getEncoder().encodeToString(new byte[16]);

    assertThatThrownBy(() -> AtRestCipher.fromBase64Key(shortKey, new SecureRandom()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining(shortKey);
  }
}
