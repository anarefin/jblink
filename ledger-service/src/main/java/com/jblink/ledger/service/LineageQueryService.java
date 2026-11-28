package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BalanceLineage;
import com.jblink.ledger.service.model.TransactionLineage;

/**
 * Fund-lineage reads for the bound tenant (ticket 38; 05 §3, §5), a port of Jblink {@code
 * lineage_queries.go}.
 */
public interface LineageQueryService {

  /**
   * The providers of a tracked balance.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_BAD_REQUEST} when the
   *     balance does not track fund lineage (Jblink answers 400)
   */
  BalanceLineage balanceLineage(String balanceId);

  /**
   * A transaction's allocation and shadow transactions.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TXN_NOT_FOUND}
   */
  TransactionLineage transactionLineage(String transactionId);
}
