package com.jblink.ledger.integration.search;

import com.jblink.ledger.queue.index.IndexDispatcher;
import com.jblink.ledger.queue.index.IndexWorker;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.SearchService;
import com.jblink.ledger.service.TransactionQueryService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Search wiring (08 §4). The {@code INDEX} dispatcher and the {@link SearchService} always exist;
 * with {@code ledger.search.typesense.url} empty the first completes every event without indexing
 * and the second reports search unavailable. With a URL, every instance migrates the schema if it
 * is the leader, and worker instances ({@code ledger.queue.worker.enabled}) run the indexer.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SearchProperties.class)
public class SearchConfiguration {

  static final String ENABLED = "!'${ledger.search.typesense.url:}'.isBlank()";

  @Bean
  IndexDispatcher searchIndexDispatcher(RedissonClient redisson, SearchProperties properties) {
    return new IndexDispatcher(redisson, properties.enabled(), properties.refreshDedupTtl());
  }

  @Bean
  SearchService searchService(SearchProperties properties) {
    return new TypesenseSearchService(
        properties.enabled() ? client(properties) : null, properties.typesense().apiKey());
  }

  @Bean
  SearchDocumentSource ledgerSearchDocuments(LedgerService ledgers) {
    return LedgerDocumentSources.ledgers(ledgers);
  }

  @Bean
  SearchDocumentSource balanceSearchDocuments(BalanceService balances) {
    return LedgerDocumentSources.balances(balances);
  }

  @Bean
  SearchDocumentSource identitySearchDocuments(
      com.jblink.ledger.service.IdentityService identities) {
    return LedgerDocumentSources.identities(identities);
  }

  @Bean
  SearchDocumentSource reconciliationSearchDocuments(
      com.jblink.ledger.service.ReconciliationService reconciliations) {
    return LedgerDocumentSources.reconciliations(reconciliations);
  }

  @Bean
  SearchDocumentSource transactionSearchDocuments(TransactionQueryService transactions) {
    return LedgerDocumentSources.transactions(transactions);
  }

  @Bean
  @ConditionalOnExpression(ENABLED)
  SearchSchemaBootstrap searchSchemaBootstrap(
      RedissonClient redisson, SearchProperties properties) {
    return new SearchSchemaBootstrap(client(properties), redisson, properties);
  }

  @Bean
  @ConditionalOnExpression(ENABLED + " && '${ledger.queue.worker.enabled:false}' == 'true'")
  IndexWorker searchIndexWorker(
      RedissonClient redisson,
      SearchProperties properties,
      List<SearchDocumentSource> sources,
      @Value("${ledger.queue.worker.instance-id:}") String instanceId,
      ObjectProvider<MeterRegistry> meters) {
    return new IndexWorker(
        redisson,
        new SearchIndexer(sources, client(properties), client(properties)).asPort(),
        properties.indexWorkerOptions(Duration.ofSeconds(1)),
        instanceId.isBlank() ? "worker-" + UUID.randomUUID() : instanceId,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  private static TypesenseClient client(SearchProperties properties) {
    return new TypesenseClient(
        properties.typesense().url(), properties.typesense().apiKey(), properties.requestTimeout());
  }
}
