package com.jblink.ledger.integration.search;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.search.reindex.*} (08 §4, ticket 34).
 *
 * @param timeout a reindex still running after this stops as failed
 * @param autoOnStartup whether the leader fills an empty Typesense from Postgres at start-up
 */
@ConfigurationProperties("ledger.search.reindex")
public record ReindexProperties(
    @DefaultValue("30m") Duration timeout, @DefaultValue("true") boolean autoOnStartup) {

  public ReindexProperties {
    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("ledger.search.reindex.timeout must be positive");
    }
  }
}
