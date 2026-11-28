package com.jblink.ledger.security.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** 07 §4.2 hardening: JWT is on only with both an issuer and an audience. */
class LedgerJwtDecodersTest {

  static final String P = "spring.security.oauth2.resourceserver.jwt.";

  @Test
  void withoutIssuerOrJwkSetUriJwtIsOff() {
    assertThat(LedgerJwtDecoders.create(new MockEnvironment())).isEmpty();
  }

  @Test
  void aJwkSetUriWithoutIssuerFailsStartUp() {
    MockEnvironment env =
        new MockEnvironment()
            .withProperty(P + "jwk-set-uri", "http://127.0.0.1:1/jwks")
            .withProperty(P + "audiences", "ledger-api");

    assertThatThrownBy(() -> LedgerJwtDecoders.create(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("issuer-uri");
  }

  @Test
  void anIssuerWithoutAudienceFailsStartUp() {
    MockEnvironment env =
        new MockEnvironment()
            .withProperty(P + "issuer-uri", "http://127.0.0.1:1/issuer")
            .withProperty(P + "jwk-set-uri", "http://127.0.0.1:1/jwks");

    assertThatThrownBy(() -> LedgerJwtDecoders.create(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("audiences");
  }

  @Test
  void issuerAndAudienceTogetherEnableJwt() {
    MockEnvironment env =
        new MockEnvironment()
            .withProperty(P + "issuer-uri", "http://127.0.0.1:1/issuer")
            .withProperty(P + "jwk-set-uri", "http://127.0.0.1:1/jwks")
            .withProperty(P + "audiences", "ledger-api, other");

    assertThat(LedgerJwtDecoders.create(env)).isPresent();
  }
}
