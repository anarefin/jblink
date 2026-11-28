package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.IdempotencyMismatchException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.GeneralLedgerIds;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.domain.PreviewBalances.Snapshot;
import com.jblink.ledger.service.domain.RequestFingerprint;
import java.math.BigInteger;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The reads of a dry run (03 §10), each in a read-only transaction of the bound tenant. Nothing
 * here writes, locks or creates: an {@code @indicator} that does not exist is answered as a virtual
 * balance instead of being created as {@link IndicatorResolver} would.
 */
@Service
@Transactional(readOnly = true)
public class PreviewReader {

  private final BalanceRepository balances;
  private final TransactionRepository transactions;
  private final QueuedDebits queuedDebits;

  public PreviewReader(
      BalanceRepository balances, TransactionRepository transactions, QueuedDebits queuedDebits) {
    this.balances = balances;
    this.transactions = transactions;
    this.queuedDebits = queuedDebits;
  }

  /**
   * Reads {@code identifier} into {@code set} unless it is there already, and answers its balance
   * id: a balance id as {@link TransactionWriter} loads it, an {@code @indicator} as {@link
   * IndicatorResolver} resolves it (by tenant, indicator and currency), else virtual.
   *
   * @param withQueuedDebit read the balance's {@code queued_debit} for the funds check (D-14)
   * @throws NotFoundException {@code BAL_NOT_FOUND}, as the real write
   */
  public String read(
      PreviewBalances set,
      String identifier,
      String currency,
      String role,
      boolean withQueuedDebit) {
    if (IndicatorResolver.isIndicator(identifier)) {
      String tenant =
          TenantContext.current()
              .orElseThrow(() ->
                  new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
      BalanceEntity found =
          balances
              .findByLedgerIdAndIndicatorAndCurrency(
                  GeneralLedgerIds.toStored(GeneralLedgerIds.PUBLIC_ID, tenant),
                  identifier,
                  currency)
              .orElse(null);
      if (found == null) {
        if (!set.has(identifier)) {
          set.add(Snapshot.virtual(identifier, currency), role);
        }
        return identifier;
      }
      add(set, found, role, withQueuedDebit);
      return found.getBalanceId();
    }
    if (!set.has(identifier)) {
      BalanceEntity found =
          balances
              .findByBalanceId(identifier)
              .orElseThrow(() ->
                  new NotFoundException(
                      ErrorCode.BAL_NOT_FOUND,
                      "Balance with ID '%s' not found".formatted(identifier)));
      add(set, found, role, withQueuedDebit);
    }
    return identifier;
  }

  /**
   * The idempotent-replay rule of 03 §3.1 without its metric: the id of the row stored under {@code
   * reference} when its fingerprint matches, empty when the reference is unused.
   *
   * @throws IdempotencyMismatchException when the stored fingerprint differs or is missing
   */
  public Optional<String> replayOf(String reference, byte[] fingerprint) {
    return transactions
        .findByReference(reference)
        .map(row -> {
          if (!RequestFingerprint.matches(row.getRequestFingerprint(), fingerprint)) {
            throw new IdempotencyMismatchException(row.getTransactionId(), row.getReference());
          }
          return row.getTransactionId();
        });
  }

  /** Whether a transaction already carries {@code reference} (uq_txn_reference). */
  public boolean referenceExists(String reference) {
    return transactions.existsByReference(reference);
  }

  /** Whether the worker's funds check of {@code t} subtracts queued debits (D-14). */
  public boolean workerSubtractsQueued(PreparedTransaction t) {
    return queuedDebits.appliesOnWorker(t);
  }

  private void add(PreviewBalances set, BalanceEntity b, String role, boolean withQueuedDebit) {
    if (set.has(b.getBalanceId())) {
      return;
    }
    BigInteger queued =
        withQueuedDebit ? queuedDebits.pendingDebit(b.getBalanceId()) : BigInteger.ZERO;
    set.add(
        new Snapshot(
            b.getBalanceId(),
            b.getCurrency(),
            b.getPrecision(),
            new BalanceAmounts(
                b.getCreditBalance(),
                b.getDebitBalance(),
                b.getInflightCreditBalance(),
                b.getInflightDebitBalance()),
            queued,
            false),
        role);
  }
}
