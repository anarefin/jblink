package com.jblink.ledger.integration.search;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import java.time.Clock;
import java.util.List;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Reindex wiring (08 §4, ticket 34). The {@link SearchReindexService} always exists and reports
 * itself disabled without a Typesense URL. With one, the leader also runs {@link StartupReindex}
 * when serving (not under a {@code --ledger.command}).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReindexProperties.class)
public class SearchReindexConfiguration {

  @Bean
  SearchReindexSource ledgerReindexSource(LedgerService ledgers) {
    return ReindexSources.ledgers(ledgers);
  }

  @Bean
  SearchReindexSource balanceReindexSource(BalanceService balances) {
    return ReindexSources.balances(balances);
  }

  @Bean
  SearchReindexSource identityReindexSource(IdentityService identities) {
    return ReindexSources.identities(identities);
  }

  @Bean
  SearchReindexSource reconciliationReindexSource(
      com.jblink.ledger.service.ReconciliationService reconciliations) {
    return ReindexSources.reconciliations(reconciliations);
  }

  @Bean
  SearchReindexSource transactionReindexSource(TransactionQueryService transactions) {
    return ReindexSources.transactions(transactions);
  }

  @Bean
  SearchReindexer searchReindexer(
      RedissonClient redisson,
      TenantService tenants,
      List<SearchReindexSource> sources,
      SearchProperties search,
      ReindexProperties reindex,
      ObjectProvider<SearchSchemaBootstrap> bootstrap,
      ObjectProvider<Clock> clock) {
    return new SearchReindexer(
        redisson,
        tenants,
        sources,
        search.enabled() ? client(search) : null,
        () -> bootstrap.ifAvailable(SearchSchemaBootstrap::migrate),
        reindex.timeout(),
        search.backpressureRetryInterval(),
        clock.getIfAvailable(Clock::systemUTC));
  }

  @Bean
  @ConditionalOnExpression(
      SearchConfiguration.ENABLED
          + " && '${ledger.command:}'.isBlank()"
          + " && '${ledger.search.reindex.auto-on-startup:true}' == 'true'")
  StartupReindex searchStartupReindex(
      SearchSchemaBootstrap bootstrap, SearchReindexer reindexer, SearchProperties search) {
    TypesenseClient client = client(search);
    return new StartupReindex(
        bootstrap,
        reindexer,
        collection ->
            client
                .retrieveCollection(collection)
                .map(c -> c.get("num_documents") instanceof Number n ? n.longValue() : 0L)
                .orElse(0L));
  }

  private static TypesenseClient client(SearchProperties properties) {
    return new TypesenseClient(
        properties.typesense().url(), properties.typesense().apiKey(), properties.requestTimeout());
  }
}
