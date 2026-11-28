package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ReconciliationService;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.FilteredPage;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The {@link SearchReindexSource}s of ledgers, balances, identities, reconciliations and
 * transactions: filtered pages through the services (so under RLS in the bound tenant), oldest
 * first with the id as tie breaker, turned into the same documents the indexer writes ({@link
 * SearchDocuments}).
 */
final class ReindexSources {

  private ReindexSources() {}

  static SearchReindexSource ledgers(LedgerService ledgers) {
    return source(SearchCollections.LEDGERS, ledgers::list, SearchDocuments::ledger);
  }

  static SearchReindexSource balances(BalanceService balances) {
    return source(SearchCollections.BALANCES, balances::list, SearchDocuments::balance);
  }

  static SearchReindexSource identities(IdentityService identities) {
    return source(SearchCollections.IDENTITIES, identities::list, SearchDocuments::identity);
  }

  /** Item 18: reconciliation runs, oldest first ({@code started_at}, then id). */
  static SearchReindexSource reconciliations(ReconciliationService reconciliations) {
    return source(
        SearchCollections.RECONCILIATIONS,
        q -> reconciliations.list(q.limit(), q.offset(), q.includeCount()),
        SearchDocuments::reconciliation);
  }

  static SearchReindexSource transactions(TransactionQueryService transactions) {
    return source(SearchCollections.TRANSACTIONS, transactions::list, SearchDocuments::transaction);
  }

  private static <T> SearchReindexSource source(
      String collection,
      Function<FilterQuery, FilteredPage<T>> list,
      BiFunction<T, String, Map<String, Object>> document) {
    return new SearchReindexSource() {
      @Override
      public String collection() {
        return collection;
      }

      @Override
      public long count() {
        Long total = list.apply(query(1, 0, true)).totalCount();
        return total == null ? 0 : total;
      }

      @Override
      public List<Map<String, Object>> page(int offset, int limit) {
        String tenant = TenantContext.require();
        return list.apply(query(limit, offset, false)).data().stream()
            .map(row -> document.apply(row, tenant))
            .toList();
      }
    };
  }

  /** One page, never larger than {@link SearchReindexService#MAX_BATCH_SIZE} rows. */
  private static FilterQuery query(int limit, int offset, boolean count) {
    int bounded = Math.clamp(limit, 1, SearchReindexService.MAX_BATCH_SIZE);
    return new FilterQuery(
        List.of(), LogicalOperator.AND, bounded, offset, null, SortOrder.ASC, count);
  }
}
