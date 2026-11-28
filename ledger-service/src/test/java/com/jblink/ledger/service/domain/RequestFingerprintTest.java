package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.model.NewTransaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * D-13, 03 §3.1: the request fingerprint is SHA-256 over a canonical form of the fields that change
 * a transaction's effect, and ignores {@code description}, {@code meta_data} and how an instant is
 * written.
 */
class RequestFingerprintTest {

  static final Instant AT = Instant.parse("2026-01-02T03:04:05.123456Z");

  /** A mutable stand-in for the request, so each case changes exactly one field. */
  static final class Req {
    @Nullable BigDecimal amount = new BigDecimal("100.25");
    @Nullable BigInteger preciseAmount;
    long precision = 100;
    String reference = "ref_1";
    String description = "rent";
    String currency = "USD";
    String source = "@World";
    String destination = "bln_dst";
    boolean allowOverdraft;
    BigDecimal overdraftLimit = BigDecimal.ZERO;
    boolean inflight;
    boolean atomic;
    boolean skipQueue = true;
    @Nullable Instant effectiveDate;
    @Nullable Instant scheduledFor;
    @Nullable Instant inflightExpiryDate;
    @Nullable Instant inflightCommitDate;
    Map<String, Object> metaData = Map.of("k", "v");

    NewTransaction build() {
      return new NewTransaction(
          amount,
          preciseAmount,
          precision,
          reference,
          description,
          currency,
          source,
          destination,
          allowOverdraft,
          overdraftLimit,
          inflight,
          atomic,
          skipQueue,
          effectiveDate,
          scheduledFor,
          inflightExpiryDate,
          inflightCommitDate,
          metaData);
    }
  }

  private static byte[] fp(UnaryOperator<Req> change) {
    Req r = change.apply(new Req());
    long precision = r.precision == 0 ? 1 : r.precision;
    BigInteger precise =
        r.preciseAmount != null
            ? r.preciseAmount
            : r.amount.multiply(BigDecimal.valueOf(precision)).toBigIntegerExact();
    return RequestFingerprint.of(r.build(), precise, precision);
  }

  private static final byte[] BASE = fp(r -> r);

  @Test
  void itIsA32ByteSha256() {
    assertThat(BASE).hasSize(32);
    assertThat(fp(r -> r)).isEqualTo(BASE);
  }

  @Test
  void theCanonicalFormHasAFixedFieldOrderAndNullsForAbsentFields() {
    assertThat(RequestFingerprint.canonical(new Req().build(), BigInteger.valueOf(10025), 100))
        .isEqualTo(
            "{\"precise_amount\":10025,\"precision\":100,\"currency\":\"USD\","
                + "\"source\":\"@World\",\"destination\":\"bln_dst\",\"sources\":null,"
                + "\"destinations\":null,\"inflight\":false,\"allow_overdraft\":false,"
                + "\"overdraft_limit\":\"0\",\"skip_queue\":true,\"scheduled_for\":null,"
                + "\"effective_date\":null,\"inflight_expiry_date\":null,"
                + "\"inflight_commit_date\":null}");
    // echo -n '<the string above>' | sha256sum
    assertThat(HexFormat.of().formatHex(BASE))
        .isEqualTo("4644478335d746edc13129eccde4e8b0405e380224c157f5da00cc6b735ea6b6");
  }

  @Test
  void descriptionMetaDataAndReferenceDoNotChangeIt() {
    assertThat(fp(r -> with(r, () -> r.description = "other"))).isEqualTo(BASE);
    assertThat(fp(r -> with(r, () -> r.metaData = Map.of("x", 1)))).isEqualTo(BASE);
    assertThat(fp(r -> with(r, () -> r.metaData = Map.of()))).isEqualTo(BASE);
    assertThat(fp(r -> with(r, () -> r.atomic = true))).isEqualTo(BASE);
  }

  @Test
  void anAmountAndTheSamePreciseAmountGiveTheSameFingerprint() {
    assertThat(
            fp(r ->
                with(
                    r,
                    () -> {
                      r.amount = null;
                      r.preciseAmount = BigInteger.valueOf(10025);
                    })))
        .isEqualTo(BASE);
  }

  @Test
  void theSameInstantWrittenWithAnotherOffsetGivesTheSameFingerprint() {
    Instant plusTwo = OffsetDateTime.parse("2026-01-02T05:04:05.123456+02:00").toInstant();
    assertThat(fp(r -> with(r, () -> r.scheduledFor = AT)))
        .isEqualTo(fp(r -> with(r, () -> r.scheduledFor = plusTwo)));
    assertThat(fp(r -> with(r, () -> r.effectiveDate = AT)))
        .isEqualTo(fp(r -> with(r, () -> r.effectiveDate = plusTwo)));
  }

  @Test
  void theOverdraftLimitIsComparedByValue() {
    byte[] one = fp(r -> with(r, () -> r.overdraftLimit = new BigDecimal("1.5")));
    assertThat(fp(r -> with(r, () -> r.overdraftLimit = new BigDecimal("1.50")))).isEqualTo(one);
    assertThat(fp(r -> with(r, () -> r.overdraftLimit = new BigDecimal("15E-1")))).isEqualTo(one);
    assertThat(fp(r -> with(r, () -> r.overdraftLimit = new BigDecimal("0.00")))).isEqualTo(BASE);
    assertThat(fp(r -> with(r, () -> r.overdraftLimit = new BigDecimal("1.6")))).isNotEqualTo(one);
  }

  @Test
  void itChangesWithAmountPartiesCurrencyPrecisionAndEveryFlag() {
    List<UnaryOperator<Req>> changes =
        List.of(
            r -> with(r, () -> r.amount = new BigDecimal("100.26")),
            r -> with(r, () -> r.precision = 1000),
            r -> with(r, () -> r.currency = "EUR"),
            r -> with(r, () -> r.source = "bln_src"),
            r -> with(r, () -> r.destination = "@Other"),
            r -> with(r, () -> r.inflight = true),
            r -> with(r, () -> r.allowOverdraft = true),
            r -> with(r, () -> r.overdraftLimit = BigDecimal.TEN),
            r -> with(r, () -> r.skipQueue = false),
            r -> with(r, () -> r.scheduledFor = AT),
            r -> with(r, () -> r.effectiveDate = AT),
            r -> with(r, () -> r.inflightExpiryDate = AT),
            r -> with(r, () -> r.inflightCommitDate = AT),
            r -> with(r, () -> r.scheduledFor = AT.plusNanos(1000)));
    for (UnaryOperator<Req> change : changes) {
      assertThat(fp(change)).isNotEqualTo(BASE);
    }
    // Fields do not bleed into one another: the same instant in two fields differs.
    assertThat(fp(r -> with(r, () -> r.scheduledFor = AT)))
        .isNotEqualTo(fp(r -> with(r, () -> r.inflightCommitDate = AT)));
  }

  @Test
  void theSplitListsAreIncludedInOrderWithSortedKeys() {
    NewTransaction t = new Req().build();
    BigInteger amt = BigInteger.valueOf(10025);
    List<Map<String, Object>> legs =
        List.of(
            Map.of("identifier", "bln_a", "distribution", "50%"),
            Map.of("distribution", "left", "identifier", "bln_b"));
    byte[] split = RequestFingerprint.of(t, amt, 100, null, legs);
    assertThat(split).isNotEqualTo(BASE);
    assertThat(RequestFingerprint.of(t, amt, 100, null, List.copyOf(legs))).isEqualTo(split);
    assertThat(RequestFingerprint.of(t, amt, 100, legs, null)).isNotEqualTo(split);
    assertThat(RequestFingerprint.of(t, amt, 100, null, legs.reversed())).isNotEqualTo(split);
    assertThat(RequestFingerprint.canonical(t, amt, 100, null, legs))
        .contains(
            "\"destinations\":[{\"distribution\":\"50%\",\"identifier\":\"bln_a\"},"
                + "{\"distribution\":\"left\",\"identifier\":\"bln_b\"}]");
  }

  @Test
  void stringsAreEscapedSoFieldsCannotBeForged() {
    assertThat(fp(r -> with(r, () -> r.source = "a\",\"destination\":\"b")))
        .isNotEqualTo(fp(r -> with(r, () -> r.source = "a")));
    Req quoted = new Req();
    quoted.currency = "U\"S\\D\n\u0001é";
    assertThat(RequestFingerprint.canonical(quoted.build(), BigInteger.ONE, 1))
        .contains("\"currency\":\"U\\\"S\\\\D\\n\\u0001é\"");
  }

  private static Req with(Req r, Runnable change) {
    change.run();
    return r;
  }
}
