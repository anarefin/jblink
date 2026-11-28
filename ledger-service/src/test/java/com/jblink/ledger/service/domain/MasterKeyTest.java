package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A-14: {@code mk_<tenant_id>_<secret>}, routable without a lookup. */
class MasterKeyTest {

  static final String TENANT = "tnt_0193f1a2-7b3c-7d4e-8f50-123456789abc";

  @Test
  void parsesTheTenantIdAndASecretThatMayContainUnderscores() {
    MasterKey key = MasterKey.parse("mk_" + TENANT + "_ab_c-d_e").orElseThrow();

    assertThat(key.tenantId()).isEqualTo(TENANT);
    assertThat(key.secret()).isEqualTo("ab_c-d_e");
  }

  @Test
  void formatsBackToTheWireForm() {
    assertThat(new MasterKey(TENANT, "s3cret").value()).isEqualTo("mk_" + TENANT + "_s3cret");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "s3cret",
        "mk_",
        "mk_tnt_abc",
        "mk_tnt__secret",
        "mk_" + TENANT + "_",
        "mk_ldg_0193f1a2-7b3c-7d4e-8f50-123456789abc_secret",
        "MK_" + TENANT + "_secret"
      })
  void rejectsMalformedKeys(String raw) {
    assertThat(MasterKey.parse(raw)).isEmpty();
  }

  @Test
  void generatedSecretsAre32RandomBytesInBase64Url() {
    String secret = MasterKey.generateSecret(new SecureRandom());

    assertThat(secret).matches("[A-Za-z0-9_-]{43}");
    assertThat(MasterKey.generateSecret(new SecureRandom())).isNotEqualTo(secret);
  }
}
