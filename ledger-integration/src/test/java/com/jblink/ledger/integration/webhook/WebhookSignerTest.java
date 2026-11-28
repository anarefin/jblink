package com.jblink.ledger.integration.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 07 §9 / D-11: {@code hex(HMAC_SHA256(secret, timestamp + "." + body))}. */
class WebhookSignerTest {

  static final String BODY =
      "{\"event\":\"transaction.applied\",\"data\":{\"transaction_id\":\"txn_1\"}}";

  // Vector computed independently: printf '%s' '1700000000.<body>' | openssl dgst -sha256 -hmac
  // whsec_test
  @Test
  void theSignatureMatchesAKnownVector() {
    assertThat(WebhookSigner.sign("whsec_test", 1_700_000_000L, BODY))
        .isEqualTo("9a4e8a07af7adecf8fc2dae35890d1e3ca25d98e6e14316c8a0bad986ed12d2c");
  }

  @Test
  void anyChangeToTheBodyTimestampOrSecretChangesTheSignature() {
    String signed = WebhookSigner.sign("whsec_test", 1_700_000_000L, BODY);
    assertThat(WebhookSigner.sign("whsec_test", 1_700_000_001L, BODY)).isNotEqualTo(signed);
    assertThat(WebhookSigner.sign("whsec_test", 1_700_000_000L, BODY + " ")).isNotEqualTo(signed);
    assertThat(WebhookSigner.sign("whsec_other", 1_700_000_000L, BODY)).isNotEqualTo(signed);
  }

  @Test
  void verifyAcceptsOnlyTheMatchingSignature() {
    String signed = WebhookSigner.sign("whsec_test", 1_700_000_000L, BODY);
    assertThat(WebhookSigner.verify("whsec_test", 1_700_000_000L, BODY, signed)).isTrue();
    assertThat(WebhookSigner.verify("whsec_test", 1_700_000_000L, BODY, "00" + signed.substring(2)))
        .isFalse();
  }
}
