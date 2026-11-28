package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.InflightRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.domain.InflightSettlement;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The reads of an inflight action, each in a read-only transaction of the bound tenant: the legs an
 * action addresses, what each still holds, and the replay rule for an action reference (IF-8;
 * Jblink {@code findInflightActionByRef}). The settlement itself re-checks under the locks ({@link
 * InflightActionWriter}).
 */
@Service
@Transactional(readOnly = true)
public class InflightLegs {

  /** An INFLIGHT leg and what it still holds. */
  public record Leg(PreparedTransaction row, BigInteger remaining, boolean voided) {}

  private final InflightRepository inflight;
  private final TransactionRepository transactions;

  public InflightLegs(InflightRepository inflight, TransactionRepository transactions) {
    this.inflight = inflight;
    this.transactions = transactions;
  }

  /**
   * The INFLIGHT legs {@code transactionId} addresses (03 §5, IF-5): the row itself, a queued
   * hold's queue copy, a split's legs or their queue copies.
   *
   * @throws NotFoundException {@code TXN_NOT_FOUND} when nothing has that id or parent
   * @throws ValidationException {@code TXN_NOT_INFLIGHT} when none of them is INFLIGHT (IF-6)
   */
  public List<Leg> of(String transactionId) {
    List<Leg> legs =
        inflight.legs(transactionId).stream()
            .map(e -> {
              PreparedTransaction row = TransactionRows.toPrepared(e);
              return new Leg(
                  row,
                  InflightSettlement.remaining(
                      row.preciseAmount(), inflight.committed(row.transactionId())),
                  inflight.voided(row.transactionId()));
            })
            .toList();
    if (!legs.isEmpty()) {
      return legs;
    }
    if (transactions.findByTransactionId(transactionId).isPresent()
        || transactions.existsByParentTransactionAndStatusIn(
            transactionId, EnumSet.allOf(TransactionStatus.class))) {
      throw new ValidationException(ErrorCode.TXN_NOT_INFLIGHT, InflightSettlement.NOT_INFLIGHT);
    }
    throw new NotFoundException(
        ErrorCode.TXN_NOT_FOUND, "transaction %s not found".formatted(transactionId));
  }

  /**
   * The ids a manual action could have named to reach {@code leg} (ticket 21): the leg, its parent
   * (a queued hold, a sync split) and, for the queue copy of a queued split's leg, the split. A
   * pending queued action under any of them is the hold's pending marker.
   */
  public List<String> actionTargets(PreparedTransaction leg) {
    List<String> targets = new java.util.ArrayList<>(3);
    targets.add(leg.transactionId());
    String parent = leg.parentTransaction();
    if (parent != null) {
      targets.add(parent);
      transactions
          .findByTransactionId(parent)
          .map(TransactionEntity::getParentTransaction)
          .ifPresent(targets::add);
    }
    return targets;
  }

  /**
   * The earlier child under {@code childReference}, if any, when it is the same action on {@code
   * leg} (Jblink {@code findInflightActionByRef}): same parent, status APPLIED for a commit or VOID
   * for a void, and for a commit with an amount, the same amount.
   *
   * @throws ConflictException {@code TXN_DUPLICATE_REFERENCE} when the reference holds anything
   *     else
   */
  public Optional<Transaction> replay(
      String childReference, String legId, InflightAction action, @Nullable BigInteger requested) {
    return transactions
        .findByReference(childReference)
        .map(row -> answer(row, childReference, legId, action, requested));
  }

  static Transaction answer(
      TransactionEntity row,
      String childReference,
      String legId,
      InflightAction action,
      @Nullable BigInteger requested) {
    boolean sameAmount =
        action == InflightAction.VOID
            || requested == null
            || requested.compareTo(row.getPreciseAmount()) == 0;
    if (!legId.equals(row.getParentTransaction())
        || row.getStatus() != InflightActionWriter.childStatus(action)
        || !sameAmount) {
      throw new ConflictException(
          ErrorCode.TXN_DUPLICATE_REFERENCE,
          "reference %s has already been used".formatted(childReference));
    }
    return TransactionRows.toModel(row, false);
  }

  /**
   * The commit amount in minor units for {@code leg}: {@code preciseAmount}, else {@code amount}
   * with the leg's precision (Jblink {@code ApplyPrecisionWithDBLookup}), else {@code null} for the
   * full remainder.
   *
   * @throws ValidationException {@code TXN_INVALID_AMOUNT} when {@code amount} rounds to zero minor
   *     units, which Jblink would read as "commit everything"
   */
  static @Nullable BigInteger requested(
      PreparedTransaction leg,
      InflightAction action,
      @Nullable BigDecimal amount,
      @Nullable BigInteger preciseAmount) {
    if (action == InflightAction.VOID) {
      return null;
    }
    if (preciseAmount != null) {
      return preciseAmount;
    }
    if (amount == null) {
      return null;
    }
    BigInteger precise = Money.preciseAmount(amount, leg.precision());
    if (precise.signum() <= 0) {
      throw new ValidationException(ErrorCode.TXN_INVALID_AMOUNT, InflightSettlement.NOT_POSITIVE);
    }
    return precise;
  }
}
