package com.jblink.ledger.app.runner;

import com.jblink.ledger.app.config.LedgerProperties;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.ReindexProgress;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code --ledger.command=reindex [--tenant=<id>] [--batch-size=<n>]} (09 §5, 08 §4): rebuilds the
 * Typesense documents of one tenant, or of every tenant, from Postgres, waits for the job and exits
 * 0 when it completed. A failed or refused job (one is already running, search is disabled, the
 * tenant does not exist) fails the run, so the process exits non-zero.
 */
@Configuration(proxyBeanMethods = false)
public class ReindexCommandConfiguration {

  private static final Logger log = LoggerFactory.getLogger(ReindexCommandConfiguration.class);

  @Bean
  ApplicationRunner ledgerReindexCommand(
      LedgerProperties ledger, SearchReindexService reindex, TenantService tenants) {
    return args -> {
      if (ledger.isReindex()) {
        reindex(args, reindex, tenants::get);
      }
    };
  }

  /**
   * Runs the command.
   *
   * @param tenantExists throws when the tenant does not exist
   * @throws IllegalStateException unless the reindex completed
   */
  static ReindexProgress reindex(
      ApplicationArguments args, SearchReindexService reindex, Consumer<String> tenantExists) {
    if (!reindex.enabled()) {
      throw new IllegalStateException(
          "reindex needs search: set ledger.search.typesense.url (JBLINK_TYPESENSE_DNS)");
    }
    String tenant = option(args, "tenant");
    if (tenant != null) {
      tenantExists.accept(tenant);
    }
    String batch = option(args, "batch-size");
    int batchSize = batch == null ? 0 : Integer.parseInt(batch);
    String scope = tenant == null ? "all tenants" : "tenant " + tenant;
    SearchReindexService.Start run = reindex.run(tenant, batchSize);
    ReindexProgress progress = run.progress();
    if (!run.started()) {
      throw new IllegalStateException("a reindex of " + scope + " is already running");
    }
    if (!ReindexProgress.COMPLETED.equals(progress.status())) {
      throw new IllegalStateException(
          "reindex of "
              + scope
              + " failed in phase "
              + progress.phase()
              + ": "
              + String.join("; ", progress.errors()));
    }
    log.info(
        "Command '{}' reindexed {} records of {} ({} errors)",
        LedgerProperties.REINDEX,
        progress.processedRecords(),
        scope,
        progress.errors().size());
    return progress;
  }

  private static @Nullable String option(ApplicationArguments args, String name) {
    List<String> values = args.getOptionValues(name);
    if (values == null || values.isEmpty() || values.getLast().isBlank()) {
      return null;
    }
    return values.getLast().trim();
  }
}
