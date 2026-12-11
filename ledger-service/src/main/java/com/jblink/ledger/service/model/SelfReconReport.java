package com.jblink.ledger.service.model;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One self-reconciliation run of one tenant (jledger 12, D-112.1): every balance recomputed from
 * its transactions and compared with the stored amounts.
 *
 * @param runId a unique id; for a scheduled run, derived from the fire time
 * @param trigger {@value #SCHEDULED} or {@value #MANUAL}
 * @param scheduledFor the schedule fire this run answers; {@code null} for a manual run
 * @param balancesChecked how many balances were compared
 * @param drifts the balances whose stored amounts differ from the recomputation, by id
 */
public record SelfReconReport(
    String runId,
    String tenantId,
    String trigger,
    @Nullable Instant scheduledFor,
    Instant startedAt,
    Instant finishedAt,
    int balancesChecked,
    List<BalanceDrift> drifts) {

  public static final String SCHEDULED = "scheduled";
  public static final String MANUAL = "manual";

  public SelfReconReport {
    drifts = List.copyOf(drifts);
  }

  /** Whether every balance matched its transactions. */
  public boolean clean() {
    return drifts.isEmpty();
  }

  /**
   * A drifting balance.
   *
   * @param fields each drifting column ({@code balance}, {@code credit_balance}, {@code
   *     debit_balance}, {@code inflight_balance}, {@code inflight_credit_balance}, {@code
   *     inflight_debit_balance}) with its stored and recomputed amounts, in minor units
   */
  public record BalanceDrift(String balanceId, Map<String, Amounts> fields) {
    public BalanceDrift {
      fields = Map.copyOf(fields);
    }
  }

  /** A stored amount and the amount its transactions give, in minor units. */
  public record Amounts(BigInteger stored, BigInteger recomputed) {}
}
