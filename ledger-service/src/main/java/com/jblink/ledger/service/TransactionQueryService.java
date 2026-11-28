package com.jblink.ledger.service;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Transaction;

/**
 * Reading back what the ledger recorded (05 §5, §13; 11 §6), a port of Jblink {@code
 * transaction_queries.go}. Every read sees only the bound tenant's rows (RLS).
 */
public interface TransactionQueryService {

  /**
   * One transaction by its {@code txn_} id.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TXN_NOT_FOUND}
   */
  Transaction get(String transactionId);

  /**
   * The row carrying exactly {@code reference}, so {@code <ref>_q} finds a queue copy (11 §6).
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TXN_NOT_FOUND}
   */
  Transaction getByReference(String reference);

  /**
   * A filtered page (05 §13), including the virtual {@code balance_id} and {@code indicator}.
   *
   * @throws com.jblink.ledger.common.exception.FilterValidationException for a field outside the
   *     transactions whitelist
   */
  FilteredPage<Transaction> list(FilterQuery query);
}
