package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.BalanceLineage;
import com.jblink.ledger.service.model.TransactionLineage;
import com.jblink.ledger.web.dto.response.BalanceLineageResponse;
import com.jblink.ledger.web.dto.response.TransactionLineageResponse;

/** Lineage models to their responses (ticket 38). */
public final class LineageMapper {

  private LineageMapper() {}

  public static BalanceLineageResponse toResponse(BalanceLineage lineage) {
    return new BalanceLineageResponse(
        lineage.balanceId(),
        lineage.totalWithLineage(),
        lineage.aggregateBalanceId(),
        lineage.providers().stream()
            .map(p ->
                new BalanceLineageResponse.Provider(
                    p.provider(), p.amount(), p.available(), p.spent(), p.shadowBalanceId()))
            .toList());
  }

  public static TransactionLineageResponse toResponse(TransactionLineage lineage) {
    return new TransactionLineageResponse(
        lineage.transactionId(),
        lineage.fundAllocation(),
        lineage.shadowTransactions().stream().map(TransactionMapper::toResponse).toList());
  }
}
