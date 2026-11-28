package com.jblink.ledger.service.model;

import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One recovery run (04 §6).
 *
 * @param trigger {@link #SCHEDULED} (the leader-elected job) or {@link #MANUAL} ({@code POST
 *     /transactions/recover})
 * @param tenantId the one tenant of a manual run; {@code null} for every tenant
 * @param examined stuck rows looked at
 * @param recovered rows settled: applied, found already processed, or rejected (Jblink counts every
 *     row that no longer needs recovery)
 * @param rejected of {@code recovered}, the rows given a REJECTED queue copy
 * @param failed rows left QUEUED for the next run
 */
public record RecoveryRun(
    String trigger,
    @Nullable String tenantId,
    Duration threshold,
    Instant startedAt,
    Instant finishedAt,
    int examined,
    int recovered,
    int rejected,
    int failed) {

  public static final String SCHEDULED = "scheduled";
  public static final String MANUAL = "manual";
}
