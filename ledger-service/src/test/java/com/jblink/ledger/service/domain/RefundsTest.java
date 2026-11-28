package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Refund construction (03 §8), porting Jblink {@code transaction_refunds_options_test.go} ({@code
 * TestPrepareRefund*}) and {@code model/transaction_refund_test.go TestRefundReference}.
 */
class RefundsTest {

  private static Transaction original(TransactionStatus status) {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("type", "deposit");
    meta.put("inflight", true);
    meta.put("atomic", true);
    meta.put("QUEUED_PARENT_TRANSACTION", "txn_parent");
    return new Transaction(
        "txn_original",
        "txn_parent",
        new BigDecimal("123.45"),
        "123.45",
        BigInteger.valueOf(12_345),
        100,
        new BigDecimal("50"),
        "bln_source",
        "bln_destination",
        "deposit_ref",
        "USD",
        "customer deposit",
        status,
        "hash",
        false,
        false,
        false,
        true,
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2026-01-02T00:00:00Z"),
        null,
        null,
        meta);
  }

  // TestRefundReference.
  @Test
  void theReferenceIsTheOriginalIdWithTheRefundSuffix() {
    assertThat(Refunds.reference("txn_abc")).isEqualTo("txn_abc_refund");
    assertThat(Refunds.isRefundOf("txn_abc_refund", "txn_abc")).isTrue();
    assertThat(Refunds.isRefundOf("txn_abc_q", "txn_abc")).isFalse();
    assertThat(Refunds.isRefundOf("txn_abc_refund", null)).isFalse();
  }

  @Test
  void theLockIsUnderTheTenantsPrefix() {
    assertThat(Refunds.lock("tnt_1", "txn_abc")).isEqualTo("ledger:tnt_1:lock:refund:txn_abc");
  }

  @Test
  void onlyAppliedAndVoidAreRefundable() {
    assertThat(TransactionStatus.values())
        .filteredOn(Refunds::refundable)
        .containsExactlyInAnyOrder(TransactionStatus.APPLIED, TransactionStatus.VOID);
  }

  // TestPrepareRefundInheritsWithoutOptions.
  @Test
  void aRefundReversesTheOriginalAndInheritsItsDescriptionAndMetadata() {
    NewTransaction refund = Refunds.of(original(TransactionStatus.APPLIED), null, Map.of(), false);

    assertThat(refund.source()).isEqualTo("bln_destination");
    assertThat(refund.destination()).isEqualTo("bln_source");
    assertThat(refund.reference()).isEqualTo("txn_original_refund");
    assertThat(refund.preciseAmount()).isEqualTo(BigInteger.valueOf(12_345));
    assertThat(refund.amount()).isNull();
    assertThat(refund.precision()).isEqualTo(100);
    assertThat(refund.currency()).isEqualTo("USD");
    assertThat(refund.description()).isEqualTo("customer deposit");
    assertThat(refund.metaData()).containsEntry("type", "deposit");
    assertThat(refund.allowOverdraft()).isTrue();
    // Unlimited: a refund must always be able to move the money back.
    assertThat(refund.overdraftLimit()).isZero();
    assertThat(refund.inflight()).isFalse();
    assertThat(refund.atomic()).isTrue();
    assertThat(refund.skipQueue()).isFalse();
    // Status, dates and the schedule are reset: the refund follows the normal record flow now.
    assertThat(refund.scheduledFor()).isNull();
    assertThat(refund.effectiveDate()).isNull();
    // No inflight dates either, so an inflight refund (of a VOID) gets no timers (ticket 21).
    assertThat(refund.inflightExpiryDate()).isNull();
    assertThat(refund.inflightCommitDate()).isNull();
  }

  // TestPrepareRefundAppliesDescription, TestPrepareRefundEmptyOverridesAreIgnored.
  @Test
  void aDescriptionReplacesTheOriginalsAndABlankOneIsIgnored() {
    Transaction original = original(TransactionStatus.APPLIED);
    assertThat(Refunds.of(original, "refund for ticket #4821", Map.of(), false).description())
        .isEqualTo("refund for ticket #4821");
    assertThat(Refunds.of(original, "", Map.of(), false).description())
        .isEqualTo("customer deposit");
    assertThat(original.description()).isEqualTo("customer deposit");
  }

  // TestPrepareRefundMergesMetaData, TestPrepareRefundDoesNotMutateOriginalMetaData.
  @Test
  void metadataIsMergedOverTheOriginalsWithNewKeysWinning() {
    Transaction original = original(TransactionStatus.APPLIED);

    NewTransaction refund =
        Refunds.of(original, null, Map.of("type", "refund", "reason", "goodwill"), false);

    assertThat(refund.metaData())
        .containsEntry("type", "refund")
        .containsEntry("reason", "goodwill")
        .containsEntry("inflight", true);
    assertThat(original.metaData()).containsEntry("type", "deposit").doesNotContainKey("reason");
  }

  // TestPrepareRefundKeepsSkipQueueBehaviour.
  @Test
  void skipQueueIsTheCallersChoice() {
    Transaction original = original(TransactionStatus.APPLIED);
    assertThat(Refunds.of(original, null, Map.of(), true).skipQueue()).isTrue();
    assertThat(Refunds.of(original, null, Map.of(), false).skipQueue()).isFalse();
  }

  // TestPrepareRefundVoidOriginalStaysInflight.
  @Test
  void theRefundOfAVoidIsInflight() {
    NewTransaction refund =
        Refunds.of(original(TransactionStatus.VOID), null, Map.of("type", "refund"), false);
    assertThat(refund.inflight()).isTrue();
  }

  // TestReconcileRefundBatchResults, TestNonSkippableRefundBatchErrors (and the mixed case of
  // TestClassifyMessageMixedRefundBatchError, raised as GEN_CONFLICT by code, D-3).
  @Test
  void aParentRefundSucceedsWhenALegWasRefundedAndTheRestWereSkippable() {
    LedgerException already = Refunds.alreadyRefunded("txn_leg_a");
    LedgerException notRefundable =
        new ValidationException(ErrorCode.TXN_INVALID_STATUS_ACTION, "rejected leg");

    assertThat(Refunds.settle("txn_p", List.of("refund_b"), List.of())).isEqualTo("refund_b");
    assertThat(Refunds.settle("txn_p", List.of("refund_b"), List.of(already, notRefundable)))
        .isEqualTo("refund_b");
  }

  @Test
  void aParentRefundWithNothingLeftToRefundIsAlreadyRefunded() {
    assertThatThrownBy(() ->
            Refunds.settle(
                "txn_p",
                List.of(),
                List.of(Refunds.alreadyRefunded("txn_a"), Refunds.alreadyRefunded("txn_b"))))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_ALREADY_REFUNDED))
        .hasMessage("transaction txn_p has already been refunded");
  }

  @Test
  void aParentRefundWithNoRefundableLegIsAnInvalidStatus() {
    assertThatThrownBy(() ->
            Refunds.settle(
                "txn_p",
                List.of(),
                List.of(new ValidationException(ErrorCode.TXN_INVALID_STATUS_ACTION, "x"))))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INVALID_STATUS_ACTION));
  }

  @Test
  void aFatalLegFailureIsTheAnswerAndAPartialRefundIsAConflict() {
    LedgerException locked =
        new ResourceLockedException(ErrorCode.GEN_RESOURCE_LOCKED, "locked", null, null);

    assertThatThrownBy(() ->
            Refunds.settle("txn_p", List.of(), List.of(Refunds.alreadyRefunded("txn_a"), locked)))
        .isSameAs(locked);
    assertThatThrownBy(() ->
            Refunds.settle(
                "txn_p", List.of("refund_b"), List.of(Refunds.alreadyRefunded("txn_a"), locked)))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_CONFLICT))
        .message()
        .doesNotContain("has already been refunded");
  }

  // D-9: the preparer then rewrites the server-owned flags whatever the merged map says.
  @Test
  void serverOwnedFlagsAreRewrittenFromTheRefundsOwnFlags() {
    NewTransaction refund =
        Refunds.of(original(TransactionStatus.APPLIED), null, Map.of("inflight", true), false);

    Map<String, Object> stored =
        ServerOwnedFlags.apply(
            refund.metaData(),
            refund.inflight(),
            refund.atomic(),
            refund.allowOverdraft(),
            refund.overdraftLimit());

    assertThat(stored)
        .doesNotContainKey("inflight")
        .doesNotContainKey("QUEUED_PARENT_TRANSACTION")
        .doesNotContainKey("overdraft_limit")
        .containsEntry("allow_overdraft", true)
        .containsEntry("type", "deposit");
  }
}
