package com.jblink.ledger.service.config;

import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The run part of {@code ledger.reconciliation.*} (08 §5.4, 09 §1.1); ticket 35 binds the upload
 * settings of the same prefix separately.
 *
 * @param defaultStrategy the strategy of an instant run that names none ({@code
 *     JBLINK_RECONCILIATION_DEFAULT_STRATEGY})
 * @param progressInterval external transactions (or groups) processed per checkpoint ({@code
 *     JBLINK_RECONCILIATION_PROGRESS_INTERVAL})
 * @param maxRetries attempts of a failing step before the run is marked failed ({@code
 *     JBLINK_RECONCILIATION_MAX_RETRIES})
 * @param retryDelay the pause between those attempts ({@code JBLINK_RECONCILIATION_RETRY_DELAY})
 * @param workers runs processed at once by one worker instance (the bounded executor)
 * @param pollInterval how often a worker looks for runs to start or resume
 * @param maxInstantTransactions the most external transactions one instant run takes (05 §11)
 */
@ConfigurationProperties("ledger.reconciliation")
public record ReconciliationProperties(
    @DefaultValue("one_to_one") String defaultStrategy,
    @DefaultValue("100") int progressInterval,
    @DefaultValue("3") int maxRetries,
    @DefaultValue("5s") Duration retryDelay,
    @DefaultValue("4") int workers,
    @DefaultValue("2s") Duration pollInterval,
    @DefaultValue("10000") int maxInstantTransactions) {

  /** The supported strategies (08 §5.3). */
  public static final Set<String> STRATEGIES = Set.of("one_to_one", "one_to_many", "many_to_one");

  public ReconciliationProperties {
    if (!STRATEGIES.contains(defaultStrategy)) {
      throw new IllegalArgumentException(
          "ledger.reconciliation.default-strategy must be one of " + STRATEGIES);
    }
    if (progressInterval < 1 || maxRetries < 1 || workers < 1 || maxInstantTransactions < 1) {
      throw new IllegalArgumentException(
          "ledger.reconciliation progress-interval, max-retries, workers and"
              + " max-instant-transactions must be >= 1");
    }
    if (retryDelay.isNegative() || !pollInterval.isPositive()) {
      throw new IllegalArgumentException(
          "ledger.reconciliation.retry-delay must be >= 0 and poll-interval positive");
    }
  }
}
