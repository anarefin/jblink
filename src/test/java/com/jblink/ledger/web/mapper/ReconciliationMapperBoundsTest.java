package com.jblink.ledger.web.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.web.dto.request.InstantReconciliationRequest;
import com.jblink.ledger.web.dto.request.MatchingRuleRequest;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Standards (money bounds): a request's {@code allowable_drift} and inline statement amounts are
 * checked with {@code Money.isBounded} in the web layer, quickly, before the service compares them.
 */
class ReconciliationMapperBoundsTest {

  private static final Duration QUICK = Duration.ofMillis(500);

  @ParameterizedTest(name = "allowable_drift {0}")
  @CsvSource({"1e-999999999", "1e999999999", "0.1234567890123456789", "1e15"})
  void anAllowableDriftOutOfRangeIsRefusedBeforeTheService(String drift) {
    MatchingRuleRequest request =
        new MatchingRuleRequest(
            "r",
            null,
            List.of(
                new MatchingRuleRequest.Criterion(
                    "amount", "equals", null, null, new BigDecimal(drift))));

    assertTimeoutPreemptively(
        QUICK,
        () ->
            assertThatThrownBy(() -> ReconciliationMapper.toModel(request))
                .isInstanceOfSatisfying(
                    LedgerException.class,
                    e -> assertThat(e.code()).isEqualTo(ErrorCode.RECON_RULE_INVALID)));
  }

  @Test
  void aDriftInRangeIsPassedOn() {
    MatchingRuleRequest request =
        new MatchingRuleRequest(
            "r",
            null,
            List.of(
                new MatchingRuleRequest.Criterion(
                    "amount", "equals", null, null, new BigDecimal("0.010000000000000000000"))));

    assertThat(ReconciliationMapper.toModel(request).criteria().getFirst().allowableDrift())
        .isEqualByComparingTo("0.01");
  }

  @ParameterizedTest(name = "amount {0}")
  @CsvSource({"1e-999999999", "1e999999999", "1234567890123456789012345678901"})
  void anInlineAmountOutOfRangeIsRefused(String amount) {
    var external =
        new InstantReconciliationRequest.ExternalTransaction(
            "e1", new BigDecimal(amount), "ref", "USD", "d", Instant.now(), "bank");

    assertTimeoutPreemptively(
        QUICK,
        () ->
            assertThatThrownBy(() -> ReconciliationMapper.toRecords(List.of(external)))
                .isInstanceOfSatisfying(
                    LedgerException.class,
                    e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR)));
  }
}
