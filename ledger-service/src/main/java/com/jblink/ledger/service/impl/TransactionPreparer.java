package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.domain.ServerOwnedFlags;
import com.jblink.ledger.service.domain.TransactionHash;
import com.jblink.ledger.service.model.NewTransaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 03 §3 steps 1-2 (Jblink {@code setTransactionMetadata}, {@code ApplyPrecision}): resolves the
 * amount exactly (AM-4, AM-5), defaults precision and the effective date, hashes the request,
 * assigns the {@code txn_} id and mirrors the flags into {@code meta_data} (D-9).
 */
@Component
public class TransactionPreparer {

  private final Clock clock;
  private final IdGenerator ids;

  public TransactionPreparer(Clock clock, IdGenerator ids) {
    this.clock = clock;
    this.ids = ids;
  }

  /**
   * The row {@code request} becomes, stored with {@code status}.
   *
   * @throws ValidationException {@code TXN_INVALID_AMOUNT} unless exactly one positive amount is
   *     given (AM-3, AM-7; the web layer refuses these first)
   */
  public PreparedTransaction prepare(NewTransaction request, TransactionStatus status) {
    // Ticket 37: a provider name becomes part of references and indicators.
    Lineage.checkProvider(request.metaData());
    long precision = Money.normalizePrecision(request.precision());
    BigInteger preciseAmount = preciseAmount(request, precision);
    // Jblink hashes the amount as sent, before deriving it from precise_amount.
    BigDecimal hashedAmount = request.amount() == null ? BigDecimal.ZERO : request.amount();
    Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
    return new PreparedTransaction(
        ids.next("txn"),
        null,
        request.reference(),
        Money.amount(preciseAmount, precision),
        preciseAmount,
        precision,
        request.currency(),
        request.description(),
        request.source(),
        request.destination(),
        request.allowOverdraft(),
        request.overdraftLimit(),
        request.inflight(),
        request.atomic(),
        request.skipQueue(),
        status,
        TransactionHash.of(
            hashedAmount,
            request.reference(),
            request.currency(),
            request.source(),
            request.destination()),
        createdAt,
        request.effectiveDate() == null ? createdAt : request.effectiveDate(),
        request.scheduledFor(),
        request.inflightExpiryDate(),
        request.inflightCommitDate(),
        ServerOwnedFlags.apply(
            request.metaData(),
            request.inflight(),
            request.atomic(),
            request.allowOverdraft(),
            request.overdraftLimit()));
  }

  private static BigInteger preciseAmount(NewTransaction request, long precision) {
    BigDecimal amount = request.amount();
    BigInteger precise = request.preciseAmount();
    if ((amount == null) == (precise == null)) {
      throw new ValidationException(
          ErrorCode.TXN_INVALID_AMOUNT, "either amount or precise_amount is required, not both");
    }
    BigInteger result =
        amount == null ? Objects.requireNonNull(precise) : Money.preciseAmount(amount, precision);
    if (result.signum() <= 0) {
      throw new ValidationException(
          ErrorCode.TXN_INVALID_AMOUNT, "transaction amount must be positive");
    }
    return result;
  }
}
