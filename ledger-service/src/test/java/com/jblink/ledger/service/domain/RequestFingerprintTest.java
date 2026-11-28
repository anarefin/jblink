package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.model.NewTransaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** 03 §3.1 (D-13): what the fingerprint covers and what it ignores. */
class RequestFingerprintTest {

  @Test
  void descriptionAndMetaDataDoNotChangeIt() {
    byte[] base = fp(txn("ref", "USD", "@World", "bln_b", false, null, "a", Map.of()));
    assertThat(fp(txn("ref", "USD", "@World", "bln_b", false, null, "other", Map.of("k", "v"))))
        .isEqualTo(base);
    assertThat(base).hasSize(32);
  }

  @Test
  void partiesCurrencyFlagsAndScheduleChangeIt() {
    byte[] base = fp(txn("ref", "USD", "@World", "bln_b", false, null, "a", Map.of()));
    assertThat(fp(txn("ref", "EUR", "@World", "bln_b", false, null, "a", Map.of())))
        .isNotEqualTo(base);
    assertThat(fp(txn("ref", "USD", "bln_c", "bln_b", false, null, "a", Map.of())))
        .isNotEqualTo(base);
    assertThat(fp(txn("ref", "USD", "@World", "bln_b", true, null, "a", Map.of())))
        .isNotEqualTo(base);
    assertThat(
            fp(
                txn(
                    "ref",
                    "USD",
                    "@World",
                    "bln_b",
                    false,
                    Instant.parse("2030-01-01T00:00:00Z"),
                    "a",
                    Map.of())))
        .isNotEqualTo(base);
  }

  @Test
  void theResolvedPreciseAmountCountsNotHowItWasSent() {
    NewTransaction t = txn("ref", "USD", "@World", "bln_b", false, null, "a", Map.of());
    assertThat(RequestFingerprint.of(t, BigInteger.valueOf(100)))
        .isNotEqualTo(RequestFingerprint.of(t, BigInteger.valueOf(101)));
  }

  private static byte[] fp(NewTransaction t) {
    return RequestFingerprint.of(t, BigInteger.valueOf(100));
  }

  private static NewTransaction txn(
      String reference,
      String currency,
      String source,
      String destination,
      boolean allowOverdraft,
      @Nullable Instant scheduledFor,
      String description,
      Map<String, Object> metaData) {
    return new NewTransaction(
        new BigDecimal("1"),
        null,
        100,
        reference,
        description,
        currency,
        source,
        destination,
        allowOverdraft,
        BigDecimal.ZERO,
        false,
        false,
        false,
        null,
        scheduledFor,
        null,
        null,
        metaData);
  }
}
