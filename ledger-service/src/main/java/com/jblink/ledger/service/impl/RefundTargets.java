package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.RefundRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.domain.Refunds;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The reads of a refund (03 §8), each in a read-only transaction of the bound tenant, linked only
 * through the server-set {@code parent_transaction} column. A queued transaction and its queue copy
 * are one refund <em>unit</em>, keyed by the QUEUED row: refunding either one refunds the transfer
 * once. {@link RefundServiceImpl} re-reads a unit under its refund lock before writing.
 */
@Service
@Transactional(readOnly = true)
public class RefundTargets {

  /**
   * What an id names.
   *
   * @param parent the id is a split or bulk parent (no row of its own); {@code units} are its legs
   * @param units the unit ids, in leg order
   */
  public record Targets(boolean parent, List<String> units) {}

  /**
   * A refund unit.
   *
   * @param root the row the unit is keyed by: a plain row, or a QUEUED or SCHEDULED row
   * @param copy the root's queue copy, once the worker has written it
   */
  public record Unit(TransactionEntity root, @Nullable TransactionEntity copy) {

    /** The row a refund reverses and becomes the child of. */
    public TransactionEntity effective() {
      return copy == null ? root : copy;
    }

    /** The worker has not applied the root yet. */
    public boolean pending() {
      return copy == null && queued(root);
    }
  }

  private final TransactionRepository transactions;
  private final RefundRepository refunds;

  public RefundTargets(TransactionRepository transactions, RefundRepository refunds) {
    this.transactions = transactions;
    this.refunds = refunds;
  }

  /**
   * The units {@code transactionId} names: its own unit when it is a row (a queue copy names its
   * QUEUED row's unit), else the legs it is the parent of.
   *
   * @throws NotFoundException {@code TXN_NOT_FOUND} when nothing has that id or parent
   */
  public Targets resolve(String transactionId) {
    Optional<TransactionEntity> row = transactions.findByTransactionId(transactionId);
    if (row.isPresent()) {
      TransactionEntity queuedRow = queuedRowOf(row.get());
      return new Targets(
          false, List.of(queuedRow == null ? transactionId : queuedRow.getTransactionId()));
    }
    List<String> legs = refunds.legs(transactionId);
    if (legs.isEmpty()) {
      throw new NotFoundException(
          ErrorCode.TXN_NOT_FOUND, "transaction %s not found".formatted(transactionId));
    }
    return new Targets(true, legs);
  }

  /** The unit keyed by {@code rootId}, as stored now. */
  public Unit unit(String rootId) {
    TransactionEntity root =
        transactions
            .findByTransactionId(rootId)
            .orElseThrow(() ->
                new NotFoundException(
                    ErrorCode.TXN_NOT_FOUND, "transaction %s not found".formatted(rootId)));
    return new Unit(root, queued(root) ? copyOf(root) : null);
  }

  /**
   * Whether the unit already has its refund: a child of the root or of its copy that moves the
   * money the other way (Jblink {@code IsTransactionRefunded}).
   */
  public boolean refunded(Unit unit) {
    List<String> parents = new ArrayList<>(List.of(unit.root().getTransactionId()));
    if (unit.copy() != null) {
      parents.add(unit.copy().getTransactionId());
    }
    TransactionEntity reversed = unit.effective();
    String source = reversed.getSource();
    String destination = reversed.getDestination();
    return source != null
        && destination != null
        && refunds.refunded(parents, /* source= */ destination, /* destination= */ source);
  }

  /**
   * The worker's ordering check for a refund queued behind a still-QUEUED original (03 §8, CG-4):
   * nothing when {@code row} is not such a refund or its original is applied; a retryable {@code
   * GEN_CONFLICT} while the original is pending (it may sit in the retry stream, ADR 0002); a
   * rejecting {@code TXN_VALIDATION_ERROR} when the original ended in anything but APPLIED.
   */
  public Optional<RuntimeException> waitingFor(PreparedTransaction row) {
    String parentId = row.parentTransaction();
    if (parentId == null || !Refunds.isRefundOf(row.reference(), parentId)) {
      return Optional.empty();
    }
    Optional<TransactionEntity> original = transactions.findByTransactionId(parentId);
    if (original.isEmpty() || !queued(original.get())) {
      return Optional.empty();
    }
    TransactionEntity copy = copyOf(original.get());
    if (copy == null) {
      return Optional.of(
          new ConflictException(
              ErrorCode.GEN_CONFLICT,
              "transaction %s is not applied yet; its refund waits for it".formatted(parentId)));
    }
    if (copy.getStatus() == TransactionStatus.APPLIED) {
      return Optional.empty();
    }
    return Optional.of(
        new ValidationException(
            ErrorCode.TXN_VALIDATION_ERROR,
            "transaction %s was not applied (%s), so its refund is rejected"
                .formatted(parentId, copy.getStatus())));
  }

  /** The QUEUED or SCHEDULED row {@code row} is the queue copy of, if it is one. */
  private @Nullable TransactionEntity queuedRowOf(TransactionEntity row) {
    String parentId = row.getParentTransaction();
    if (parentId == null) {
      return null;
    }
    return transactions
        .findByTransactionId(parentId)
        .filter(RefundTargets::queued)
        .filter(p -> row.getReference().equals(p.getReference() + QueueCopies.REFERENCE_SUFFIX))
        .orElse(null);
  }

  private @Nullable TransactionEntity copyOf(TransactionEntity queuedRow) {
    return transactions
        .findByReference(queuedRow.getReference() + QueueCopies.REFERENCE_SUFFIX)
        .filter(c -> queuedRow.getTransactionId().equals(c.getParentTransaction()))
        .orElse(null);
  }

  static boolean queued(TransactionEntity row) {
    return row.getStatus() == TransactionStatus.QUEUED
        || row.getStatus() == TransactionStatus.SCHEDULED;
  }
}
