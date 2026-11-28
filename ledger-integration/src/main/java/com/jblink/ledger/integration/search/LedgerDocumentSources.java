package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ReconciliationService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.Transaction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The {@link SearchDocumentSource}s of ledgers, balances, identities, reconciliations and
 * transactions, reading through the services (so under RLS in the bound tenant). A transaction
 * refresh also re-reads the rows whose {@code parent_transaction} is the id, because a metadata
 * update stamps them too (05 §9).
 */
final class LedgerDocumentSources {

  static final int PAGE = 100;

  private LedgerDocumentSources() {}

  static SearchDocumentSource ledgers(LedgerService ledgers) {
    return source(
        SearchCollections.LEDGERS,
        (id, refresh) ->
            one(() -> SearchDocuments.ledger(ledgers.get(id), TenantContext.require())));
  }

  static SearchDocumentSource balances(BalanceService balances) {
    return source(
        SearchCollections.BALANCES,
        (id, refresh) ->
            one(() -> SearchDocuments.balance(balances.get(id, false), TenantContext.require())));
  }

  static SearchDocumentSource identities(com.jblink.ledger.service.IdentityService identities) {
    return source(
        SearchCollections.IDENTITIES,
        (id, refresh) ->
            one(() -> SearchDocuments.identity(identities.get(id), TenantContext.require())));
  }

  /** Item 18: a reconciliation run, as {@code GET /reconciliation/{id}} reads it. */
  static SearchDocumentSource reconciliations(ReconciliationService reconciliations) {
    return source(
        SearchCollections.RECONCILIATIONS,
        (id, refresh) ->
            one(() ->
                SearchDocuments.reconciliation(reconciliations.get(id), TenantContext.require())));
  }

  static SearchDocumentSource transactions(TransactionQueryService transactions) {
    return source(
        SearchCollections.TRANSACTIONS,
        (id, refresh) -> {
          String tenant = TenantContext.require();
          List<Map<String, Object>> docs =
              new ArrayList<>(one(() -> SearchDocuments.transaction(transactions.get(id), tenant)));
          if (refresh) {
            for (int offset = 0; ; offset += PAGE) {
              List<Transaction> page =
                  transactions
                      .list(
                          new FilterQuery(
                              List.of(
                                  FilterCondition.of("parent_transaction", FilterOperator.EQ, id)),
                              LogicalOperator.AND,
                              PAGE,
                              offset,
                              null,
                              SortOrder.ASC,
                              false))
                      .data();
              page.forEach(t -> docs.add(SearchDocuments.transaction(t, tenant)));
              if (page.size() < PAGE) {
                break;
              }
            }
          }
          return docs;
        });
  }

  private interface Loader {
    List<Map<String, Object>> load(String id, boolean refresh);
  }

  private static SearchDocumentSource source(String collection, Loader loader) {
    return new SearchDocumentSource() {
      @Override
      public String collection() {
        return collection;
      }

      @Override
      public List<Map<String, Object>> load(String id, boolean refresh) {
        return loader.load(id, refresh);
      }
    };
  }

  private static List<Map<String, Object>> one(Supplier<Map<String, Object>> read) {
    try {
      return List.of(read.get());
    } catch (NotFoundException e) {
      return List.of();
    }
  }
}
