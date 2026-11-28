package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.persistence.repository.TransactionQueryRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Transaction;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Transaction reads under RLS (05 §5, §13). Rows are read back with {@code skip_queue = false}. */
@Service
@Transactional(readOnly = true)
public class TransactionQueryServiceImpl implements TransactionQueryService {

  private final TransactionRepository transactions;
  private final TransactionQueryRepository queries;

  public TransactionQueryServiceImpl(
      TransactionRepository transactions, TransactionQueryRepository queries) {
    this.transactions = transactions;
    this.queries = queries;
  }

  @Override
  public Transaction get(String transactionId) {
    return transactions
        .findByTransactionId(transactionId)
        .map(e -> TransactionRows.toModel(e, false))
        .orElseThrow(() ->
            new NotFoundException(
                ErrorCode.TXN_NOT_FOUND,
                "Transaction with ID '%s' not found".formatted(transactionId)));
  }

  @Override
  public Transaction getByReference(String reference) {
    return transactions
        .findByReference(reference)
        .map(e -> TransactionRows.toModel(e, false))
        .orElseThrow(() ->
            new NotFoundException(
                ErrorCode.TXN_NOT_FOUND,
                "Transaction with reference '%s' not found".formatted(reference)));
  }

  @Override
  public FilteredPage<Transaction> list(FilterQuery query) {
    List<Transaction> page =
        queries.find(query).stream().map(e -> TransactionRows.toModel(e, false)).toList();
    return new FilteredPage<>(page, query.includeCount() ? queries.count(query) : null);
  }
}
