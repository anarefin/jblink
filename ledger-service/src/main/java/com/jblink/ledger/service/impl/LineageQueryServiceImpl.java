package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.LineageMappingRow;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.LineageRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.LineageQueryService;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.model.BalanceLineage;
import com.jblink.ledger.service.model.TransactionLineage;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link LineageQueryService} (ticket 38), a port of Jblink {@code GetBalanceLineage} and {@code
 * GetTransactionLineage}. Everything is read under RLS, so another tenant's ids are not found.
 */
@Service
@Transactional(readOnly = true)
public class LineageQueryServiceImpl implements LineageQueryService {

  private final BalanceRepository balances;
  private final TransactionRepository transactions;
  private final LineageRepository lineage;

  public LineageQueryServiceImpl(
      BalanceRepository balances, TransactionRepository transactions, LineageRepository lineage) {
    this.balances = balances;
    this.transactions = transactions;
    this.lineage = lineage;
  }

  @Override
  public BalanceLineage balanceLineage(String balanceId) {
    BalanceEntity balance =
        balances
            .findByBalanceId(balanceId)
            .orElseThrow(
                () -> new NotFoundException(ErrorCode.BAL_NOT_FOUND, BalanceServiceImpl.NOT_FOUND));
    if (!balance.isTrackFundLineage()) {
      throw new ValidationException(
          ErrorCode.GEN_BAD_REQUEST,
          "balance %s does not have fund lineage tracking enabled".formatted(balanceId));
    }
    List<BalanceLineage.Provider> providers = new ArrayList<>();
    BigInteger total = BigInteger.ZERO;
    String aggregate = "";
    for (LineageMappingRow m : lineage.mappings(balanceId)) {
      Optional<BalanceEntity> shadow = balances.findByBalanceId(m.shadowBalanceId());
      if (shadow.isEmpty()) {
        continue;
      }
      BigInteger debit = shadow.get().getDebitBalance();
      BigInteger credit = shadow.get().getCreditBalance();
      BigInteger available = debit.subtract(credit);
      providers.add(
          new BalanceLineage.Provider(m.provider(), debit, available, credit, m.shadowBalanceId()));
      total = total.add(available);
      if (aggregate.isEmpty()) {
        aggregate = m.aggregateBalanceId();
      }
    }
    return new BalanceLineage(balanceId, total, aggregate, List.copyOf(providers));
  }

  @Override
  public TransactionLineage transactionLineage(String transactionId) {
    TransactionEntity txn =
        transactions
            .findByTransactionId(transactionId)
            .orElseThrow(() ->
                new NotFoundException(
                    ErrorCode.TXN_NOT_FOUND,
                    "Transaction with ID '%s' not found".formatted(transactionId)));
    return new TransactionLineage(
        transactionId,
        fundAllocation(txn.getMetaData().get(Lineage.FUND_ALLOCATION_KEY)),
        lineage.shadowTransactions(transactionId).stream()
            .map(e -> TransactionRows.toModel(e, false))
            .toList());
  }

  /** Jblink {@code extractFundAllocation}: the list's map entries, {@code null} when absent. */
  private static @Nullable List<Map<String, Object>> fundAllocation(@Nullable Object stored) {
    if (!(stored instanceof List<?> list)) {
      return null;
    }
    List<Map<String, Object>> result = new ArrayList<>(list.size());
    for (Object entry : list) {
      if (entry instanceof Map<?, ?> m) {
        Map<String, Object> copy = new LinkedHashMap<>();
        m.forEach((k, v) -> copy.put(String.valueOf(k), v));
        result.add(copy);
      }
    }
    return result;
  }
}
