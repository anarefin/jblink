package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import com.jblink.ledger.service.model.TransactionPreview.Rejection;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A dry-run preview under construction (03 §10). */
final class PreviewDraft {

  boolean wouldApply = true;
  @Nullable Rejection rejection;
  @Nullable String operation;
  @Nullable TransactionStatus status;
  @Nullable String reference;
  @Nullable String currency;
  BigInteger preciseAmount = BigInteger.ZERO;
  long precision = 1;
  List<BalanceProjection> balances = new ArrayList<>();
  final List<LegProjection> legs = new ArrayList<>();
  final List<String> notes = new ArrayList<>();

  static PreviewDraft of(NewTransaction t) {
    PreviewDraft d = new PreviewDraft();
    d.reference = t.reference();
    d.currency = t.currency();
    d.precision = Money.normalizePrecision(t.precision());
    d.status = finalStatus(t.inflight());
    return d;
  }

  /** The status a row ends in once applied (Jblink {@code normalizePreviewStatus}). */
  static TransactionStatus finalStatus(boolean inflight) {
    return inflight ? TransactionStatus.INFLIGHT : TransactionStatus.APPLIED;
  }

  void amounts(BigInteger precise, long precision) {
    this.preciseAmount = precise;
    this.precision = precision;
  }

  void reject(LedgerException e) {
    wouldApply = false;
    if (rejection == null) {
      rejection = Rejection.of(e);
    }
  }

  void replayedAs(String transactionId) {
    wouldApply = false;
    notes.add(
        ("reference %s is already recorded as %s by the same request; a real call replays it"
                + " (Idempotent-Replayed) and moves nothing")
            .formatted(reference, transactionId));
  }

  TransactionPreview build() {
    return new TransactionPreview(
        wouldApply,
        rejection,
        operation,
        status,
        reference,
        currency,
        Money.amount(preciseAmount, precision),
        preciseAmount,
        precision,
        balances,
        legs,
        notes);
  }
}
