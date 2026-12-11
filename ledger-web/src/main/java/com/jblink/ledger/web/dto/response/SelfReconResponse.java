package com.jblink.ledger.web.dto.response;

import com.jblink.ledger.service.model.SelfReconReport;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/self-recon/run} (jledger 12, D-112.1): one self-reconciliation run. Amounts
 * are minor units as decimal strings, as in the {@code ledger.self_recon.drift} event.
 *
 * @param trigger {@code manual} here; {@code scheduled} in events of the daily job
 * @param scheduledFor the schedule fire a scheduled run answers; null for a manual run
 * @param clean whether every balance matched its transactions
 * @param drifts every drifting balance, by id
 */
public record SelfReconResponse(
    String runId,
    String tenantId,
    String trigger,
    @Nullable Instant scheduledFor,
    Instant startedAt,
    Instant finishedAt,
    boolean clean,
    int balancesChecked,
    int driftingBalances,
    List<SelfReconDrift> drifts) {

  /**
   * A drifting balance.
   *
   * @param fields each drifting column ({@code balance}, {@code credit_balance}, {@code
   *     debit_balance}, {@code inflight_balance}, {@code inflight_credit_balance}, {@code
   *     inflight_debit_balance}) with its stored amount and the amount its transactions give
   */
  public record SelfReconDrift(String balanceId, Map<String, SelfReconAmounts> fields) {}

  /** A stored amount and the recomputed one, in minor units. */
  public record SelfReconAmounts(String stored, String recomputed) {}

  public static SelfReconResponse of(SelfReconReport report) {
    return new SelfReconResponse(
        report.runId(),
        report.tenantId(),
        report.trigger(),
        report.scheduledFor(),
        report.startedAt(),
        report.finishedAt(),
        report.clean(),
        report.balancesChecked(),
        report.drifts().size(),
        report.drifts().stream().map(SelfReconResponse::drift).toList());
  }

  private static SelfReconDrift drift(SelfReconReport.BalanceDrift d) {
    Map<String, SelfReconAmounts> fields = new TreeMap<>();
    d.fields()
        .forEach((name, a) ->
            fields.put(
                name, new SelfReconAmounts(a.stored().toString(), a.recomputed().toString())));
    return new SelfReconDrift(d.balanceId(), fields);
  }
}
