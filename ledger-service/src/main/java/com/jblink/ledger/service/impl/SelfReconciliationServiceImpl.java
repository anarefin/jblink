package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.repository.SelfReconRepository;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.SelfReconReport;
import com.jblink.ledger.service.model.SelfReconReport.Amounts;
import com.jblink.ledger.service.model.SelfReconReport.BalanceDrift;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link SelfReconciliationService}: one REPEATABLE READ transaction reads every balance next to
 * its recomputation ({@link SelfReconRepository}), so concurrent postings never show as drift, and
 * records the run's event in {@code ledger_events} when it commits.
 */
@Service
public class SelfReconciliationServiceImpl implements SelfReconciliationService {

  /** Counter: balances found drifting, summed over runs; always tagged {@code tenant}. */
  public static final String DRIFT_METRIC = LedgerMetrics.SELF_RECON_DRIFT;

  /** Counter: runs, tagged {@code outcome} {@code clean} or {@code drift}. */
  public static final String RUNS_METRIC = "ledger.self_recon.runs";

  static final String AGGREGATE = "self_recon";

  private static final Logger log = LoggerFactory.getLogger(SelfReconciliationServiceImpl.class);

  private final SelfReconRepository repository;
  private final LedgerEventSink sink;
  private final Clock clock;
  private final MeterRegistry meters;
  private final IdGenerator ids;

  SelfReconciliationServiceImpl(
      SelfReconRepository repository,
      LedgerEventSink sink,
      Clock clock,
      ObjectProvider<MeterRegistry> meters,
      IdGenerator ids) {
    this.repository = repository;
    this.sink = sink;
    this.clock = clock;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
    this.ids = ids;
    // Registered at zero (jledger 18, D-118.2): Prometheus then sees the first drift as an
    // increase of an existing series, which the SelfReconDrift alert needs.
    this.meters.counter(DRIFT_METRIC);
    this.meters.counter(RUNS_METRIC, "outcome", "clean");
    this.meters.counter(RUNS_METRIC, "outcome", "drift");
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Instant> lastScheduledFire() {
    TenantContext.require();
    return repository.lastFire();
  }

  @Override
  @Transactional(isolation = Isolation.REPEATABLE_READ)
  public SelfReconReport run(@Nullable Instant scheduledFor) {
    String tenant = TenantContext.require();
    Instant started = clock.instant();
    String runId =
        scheduledFor == null ? ids.next("sr") : "sr_sched_" + scheduledFor.getEpochSecond();
    if (scheduledFor != null) {
      repository.recordFire(tenant, scheduledFor);
    }
    List<SelfReconRepository.Row> rows = repository.recompute();
    List<BalanceDrift> drifts = new ArrayList<>();
    for (SelfReconRepository.Row r : rows) {
      // Read the row here, inside the transaction (ArchitectureTest: repository types only there).
      BigInteger credit = r.recomputedCredit();
      BigInteger debit = r.recomputedDebit();
      BigInteger inflightCredit = r.recomputedInflightCredit();
      BigInteger inflightDebit = r.recomputedInflightDebit();
      Map<String, Amounts> fields = new LinkedHashMap<>();
      compare(fields, "balance", r.balance(), credit.subtract(debit));
      compare(fields, "credit_balance", r.creditBalance(), credit);
      compare(fields, "debit_balance", r.debitBalance(), debit);
      compare(
          fields, "inflight_balance", r.inflightBalance(), inflightCredit.subtract(inflightDebit));
      compare(fields, "inflight_credit_balance", r.inflightCreditBalance(), inflightCredit);
      compare(fields, "inflight_debit_balance", r.inflightDebitBalance(), inflightDebit);
      if (!fields.isEmpty()) {
        drifts.add(new BalanceDrift(r.balanceId(), fields));
      }
    }
    SelfReconReport report =
        new SelfReconReport(
            runId,
            tenant,
            scheduledFor == null ? SelfReconReport.MANUAL : SelfReconReport.SCHEDULED,
            scheduledFor,
            started,
            clock.instant(),
            rows.size(),
            drifts);
    record(report);
    return report;
  }

  private void record(SelfReconReport report) {
    String event =
        report.clean() ? LedgerEventNames.SELF_RECON_COMPLETED : LedgerEventNames.SELF_RECON_DRIFT;
    Map<String, Object> payload = OutboxWrites.payload(event);
    payload.put("run_id", report.runId());
    payload.put("trigger", report.trigger());
    if (report.scheduledFor() != null) {
      payload.put("scheduled_for", report.scheduledFor().toString());
    }
    payload.put("started_at", report.startedAt().toString());
    payload.put("finished_at", report.finishedAt().toString());
    payload.put("balances_checked", report.balancesChecked());
    payload.put("drifting_balances", report.drifts().size());
    if (!report.clean()) {
      List<Map<String, Object>> listed = new ArrayList<>();
      for (BalanceDrift d : report.drifts()) {
        if (listed.size() == MAX_EVENT_DRIFTS) {
          break;
        }
        listed.add(json(d));
      }
      payload.put("drifts", listed);
      payload.put("drifts_truncated", report.drifts().size() > MAX_EVENT_DRIFTS);
    }
    String dedupKey =
        event
            + ":"
            + (report.scheduledFor() == null
                ? report.runId()
                : "fire:" + report.scheduledFor().getEpochSecond());
    sink.emit(event, AGGREGATE, report.runId(), dedupKey, payload);

    meters
        .counter(
            RUNS_METRIC, LedgerMetrics.withTenant("outcome", report.clean() ? "clean" : "drift"))
        .increment();
    if (!report.clean()) {
      meters.counter(DRIFT_METRIC, LedgerMetrics.withTenant()).increment(report.drifts().size());
      log.error(
          "self-reconciliation found drift: tenant={} run_id={} drifting_balances={}",
          report.tenantId(),
          report.runId(),
          report.drifts().size());
    } else {
      log.info(
          "self-reconciliation clean: tenant={} run_id={} balances_checked={}",
          report.tenantId(),
          report.runId(),
          report.balancesChecked());
    }
  }

  private static Map<String, Object> json(BalanceDrift d) {
    Map<String, Object> fields = new TreeMap<>();
    d.fields()
        .forEach((name, a) ->
            fields.put(
                name,
                Map.of("stored", a.stored().toString(), "recomputed", a.recomputed().toString())));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("balance_id", d.balanceId());
    out.put("fields", fields);
    return out;
  }

  /** Records {@code field} when its stored amount differs from the recomputation. */
  private static void compare(
      Map<String, Amounts> out, String field, BigInteger stored, BigInteger recomputed) {
    if (stored.compareTo(recomputed) != 0) {
      out.put(field, new Amounts(stored, recomputed));
    }
  }
}
