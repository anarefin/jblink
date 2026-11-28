package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 03 §3.1: the split lists are part of the request fingerprint. */
class SplitFingerprintTest {

  private static final BigInteger TOTAL = BigInteger.valueOf(1000);

  private static NewTransaction base(String source, String destination) {
    return new NewTransaction(
        new BigDecimal("10"),
        null,
        100,
        "ref",
        "d",
        "USD",
        source,
        destination,
        false,
        BigDecimal.ZERO,
        false,
        false,
        true,
        null,
        null,
        null,
        null,
        Map.of());
  }

  private static Distribution d(String id, String distribution) {
    return new Distribution(id, distribution, "", "");
  }

  private static byte[] destinations(Distribution... entries) {
    return SplitFingerprint.of(
        new NewSplitTransaction(base("bln_src", ""), List.of(), List.of(entries)), TOTAL, 100);
  }

  @Test
  void theSameSplitHasTheSameFingerprint() {
    assertThat(destinations(d("a", "60%"), d("b", "left")))
        .isEqualTo(destinations(d("a", "60%"), d("b", "left")));
  }

  @Test
  void aDifferentSplitHasADifferentFingerprint() {
    byte[] split = destinations(d("a", "60%"), d("b", "left"));
    assertThat(destinations(d("a", "50%"), d("b", "left"))).isNotEqualTo(split);
    assertThat(destinations(d("b", "left"), d("a", "60%"))).isNotEqualTo(split);
    assertThat(destinations(d("a", "60%"), d("c", "left"))).isNotEqualTo(split);
    assertThat(destinations(new Distribution("a", "", "600", ""), d("b", "left")))
        .isNotEqualTo(destinations(d("a", "6"), d("b", "left")));
  }

  @Test
  void theSplitSideMattersAndASplitDiffersFromASingleTransfer() {
    byte[] onDestinations = destinations(d("a", "left"));
    byte[] onSources =
        SplitFingerprint.of(
            new NewSplitTransaction(base("", "bln_src"), List.of(d("a", "left")), List.of()),
            TOTAL,
            100);
    assertThat(onSources).isNotEqualTo(onDestinations);
    assertThat(RequestFingerprint.of(base("bln_src", "a"), TOTAL, 100))
        .isNotEqualTo(onDestinations);
  }
}
