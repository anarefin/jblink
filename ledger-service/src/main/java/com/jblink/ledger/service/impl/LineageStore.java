package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.LineageMappingRow;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.LineageRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import java.math.BigInteger;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database side of {@link LineageProcessorImpl} (ticket 37), each call its own short
 * transaction under the bound tenant. The processor posts its derived transactions through {@link
 * TransactionApplier}, which commits on its own, so this bean never spans one.
 */
@Service
@Transactional
public class LineageStore {

  /** The original transaction as the processor needs it. */
  record Original(
      String transactionId,
      String reference,
      BigInteger preciseAmount,
      long precision,
      String currency,
      Map<String, Object> metaData) {}

  /** A tracked balance as the processor needs it. */
  record TrackedBalance(
      String balanceId,
      boolean tracked,
      @org.jspecify.annotations.Nullable String identityId,
      String allocationStrategy) {}

  private final TransactionRepository transactions;
  private final BalanceRepository balances;
  private final LineageRepository lineage;

  public LineageStore(
      TransactionRepository transactions, BalanceRepository balances, LineageRepository lineage) {
    this.transactions = transactions;
    this.balances = balances;
    this.lineage = lineage;
  }

  @Transactional(readOnly = true)
  public Optional<Original> transaction(String transactionId) {
    return transactions.findByTransactionId(transactionId).map(LineageStore::original);
  }

  @Transactional(readOnly = true)
  public Optional<TrackedBalance> balance(String balanceId) {
    return balances
        .findByBalanceId(balanceId)
        .map(b ->
            new TrackedBalance(
                b.getBalanceId(),
                b.isTrackFundLineage(),
                b.getIdentityId(),
                b.getAllocationStrategy()));
  }

  /** {@code debit_balance − credit_balance} of each shadow balance: what is still unspent. */
  @Transactional(readOnly = true)
  public Map<String, BigInteger> available(Collection<String> shadowBalanceIds) {
    Map<String, BigInteger> result = new LinkedHashMap<>();
    for (String id : shadowBalanceIds) {
      balances.findByBalanceId(id).ifPresent(b -> result.put(id, available(b)));
    }
    return result;
  }

  /** The {@code precise_amount} of the transaction with {@code reference}, if it exists. */
  @Transactional(readOnly = true)
  public Optional<BigInteger> postedAmount(String reference) {
    return transactions.findByReference(reference).map(TransactionEntity::getPreciseAmount);
  }

  @Transactional(readOnly = true)
  public List<LineageMappingRow> mappings(String balanceId) {
    return lineage.mappings(balanceId);
  }

  public void upsertMapping(
      String balanceId,
      String provider,
      String shadowBalanceId,
      String aggregateBalanceId,
      String identityId) {
    lineage.upsertMapping(balanceId, provider, shadowBalanceId, aggregateBalanceId, identityId);
  }

  /** Whether an older lineage event of any of {@code balanceIds} is still undelivered. */
  @Transactional(readOnly = true)
  public boolean hasEarlierUnfinished(long eventId, Collection<String> balanceIds) {
    for (String id : balanceIds) {
      if (lineage.hasEarlierUnfinished(eventId, id)) {
        return true;
      }
    }
    return false;
  }

  private static BigInteger available(BalanceEntity shadow) {
    return shadow.getDebitBalance().subtract(shadow.getCreditBalance());
  }

  private static Original original(TransactionEntity t) {
    return new Original(
        t.getTransactionId(),
        t.getReference(),
        t.getPreciseAmount(),
        t.getPrecision(),
        t.getCurrency(),
        t.getMetaData());
  }
}
