package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigDecimal;

/** Maps prepared transactions to rows and rows to the service model. */
public final class TransactionRows {

  private TransactionRows() {}

  public static TransactionEntity toEntity(PreparedTransaction t) {
    TransactionEntity e =
        new TransactionEntity(
            t.transactionId(),
            t.reference(),
            t.amount(),
            t.preciseAmount(),
            t.precision(),
            t.currency(),
            t.status(),
            t.createdAt(),
            t.effectiveDate());
    e.setParentTransaction(t.parentTransaction());
    e.setSource(t.source());
    e.setDestination(t.destination());
    e.setDescription(t.description());
    e.setHash(t.hash());
    e.setAllowOverdraft(t.allowOverdraft());
    e.setOverdraftLimit(t.overdraftLimit());
    e.setInflight(t.inflight());
    e.setAtomic(t.atomic());
    e.setScheduledFor(t.scheduledFor());
    e.setInflightExpiryDate(t.inflightExpiryDate());
    e.setInflightCommitDate(t.inflightCommitDate());
    e.setMetaData(t.metaData());
    return e;
  }

  /**
   * A stored row as a {@link PreparedTransaction} again, so a worker can derive the rows it writes
   * (queue copy, ticket 14) from what Postgres holds rather than from a queue payload.
   *
   * @throws IllegalStateException when the row has no source or destination
   */
  public static PreparedTransaction toPrepared(TransactionEntity e) {
    String source = e.getSource();
    String destination = e.getDestination();
    if (source == null || destination == null) {
      throw new IllegalStateException(
          "transaction " + e.getTransactionId() + " has no source or destination");
    }
    return new PreparedTransaction(
        e.getTransactionId(),
        e.getParentTransaction(),
        e.getReference(),
        e.getAmount(),
        e.getPreciseAmount(),
        e.getPrecision(),
        e.getCurrency(),
        e.getDescription() == null ? "" : e.getDescription(),
        source,
        destination,
        e.isAllowOverdraft(),
        e.getOverdraftLimit() == null ? BigDecimal.ZERO : e.getOverdraftLimit(),
        e.isInflight(),
        e.isAtomic(),
        false,
        e.getStatus(),
        e.getHash() == null ? "" : e.getHash(),
        e.getCreatedAt(),
        e.getEffectiveDate(),
        e.getScheduledFor(),
        e.getInflightExpiryDate(),
        e.getInflightCommitDate(),
        e.getMetaData());
  }

  /**
   * The service model of a stored row.
   *
   * @param skipQueue the request flag, which is not stored ({@code false} for rows read back)
   */
  public static Transaction toModel(TransactionEntity e, boolean skipQueue) {
    return new Transaction(
        e.getTransactionId(),
        e.getParentTransaction(),
        Money.amount(e.getPreciseAmount(), e.getPrecision()),
        Money.amountString(e.getPreciseAmount(), e.getPrecision()),
        e.getPreciseAmount(),
        e.getPrecision(),
        e.getOverdraftLimit(),
        e.getSource(),
        e.getDestination(),
        e.getReference(),
        e.getCurrency(),
        e.getDescription(),
        e.getStatus(),
        e.getHash(),
        e.isAllowOverdraft(),
        e.isInflight(),
        skipQueue,
        e.isAtomic(),
        e.getCreatedAt(),
        e.getEffectiveDate(),
        e.getScheduledFor(),
        e.getInflightExpiryDate(),
        e.getInflightCommitDate(),
        e.getMetaData());
  }
}
