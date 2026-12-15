package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.persistence.entity.LedgerEntity;
import com.jblink.ledger.persistence.repository.LedgerRepository;
import com.jblink.ledger.service.EodService;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.config.ExportProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.EodRun;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * End of day (jledger 17, D-117.1): EOD snapshots of every balance for the business date in one
 * consistent read, the integrity check (the balances of each currency sum to zero, since every
 * posting debits one balance exactly what it credits another; the hash chain verifies), then the
 * run and its event in one transaction. With {@code ledger.export.after-eod} a passed run starts an
 * export of its business date. Logs carry only the date and counts.
 *
 * <p>Each recorded run increments {@value #RUNS_METRIC} tagged {@code outcome} {@code passed} or
 * {@code failed} (jledger 18, D-118.2). Both series are registered at zero on start-up, so
 * Prometheus sees a failed run as an increase rather than as a new series.
 */
@Service
public class EodServiceImpl implements EodService {

  /** Counter: recorded EOD runs, tagged {@code outcome} {@code passed} or {@code failed}. */
  public static final String RUNS_METRIC = "ledger.eod.runs";

  private static final Logger log = LoggerFactory.getLogger(EodServiceImpl.class);

  private final EodSnapshotWriter writer;
  private final EodRecorder recorder;
  private final HashChainService chain;
  private final BusinessTimezone timezone;
  private final ExportService exports;
  private final ExportProperties exportProperties;
  private final MeterRegistry meters;
  private final LedgerRepository ledgers;

  EodServiceImpl(
      EodSnapshotWriter writer,
      EodRecorder recorder,
      HashChainService chain,
      BusinessTimezone timezone,
      ExportService exports,
      ExportProperties exportProperties,
      ObjectProvider<MeterRegistry> meters,
      LedgerRepository ledgers) {
    this.ledgers = ledgers;
    this.writer = writer;
    this.recorder = recorder;
    this.chain = chain;
    this.timezone = timezone;
    this.exports = exports;
    this.exportProperties = exportProperties;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
    this.meters.counter(RUNS_METRIC, "outcome", "passed");
    this.meters.counter(RUNS_METRIC, "outcome", "failed");
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Instant> openedAt() {
    return ledgers
        .findByLedgerId(LedgerRepository.GENERAL_LEDGER_ID)
        .map(LedgerEntity::getCreatedAt);
  }

  @Override
  public Outcome close(LocalDate businessDate, int batchSize) {
    if (batchSize < 1) {
      throw new ValidationException("batch_size must be a positive integer");
    }
    Optional<EodRun> closed = recorder.find(businessDate);
    if (closed.isPresent()) {
      return new Outcome(closed.get(), 0, false);
    }
    // As of the end of the business date, the same cut as the export's.
    Instant cutoff = timezone.endOf(businessDate);
    EodSnapshotWriter.Result snapshot = writer.snapshot(businessDate, cutoff, batchSize);
    ChainReport report = chain.verify();

    List<Map<String, Object>> currencies = new ArrayList<>();
    List<String> unbalanced = new ArrayList<>();
    int count = 0;
    for (EodSnapshotWriter.Sum sum : snapshot.sums()) {
      Map<String, Object> c = new LinkedHashMap<>();
      c.put("currency", sum.currency());
      c.put("sum", sum.sum().toString());
      c.put("snapshots", sum.snapshots());
      currencies.add(c);
      count += (int) sum.snapshots();
      if (sum.sum().signum() != 0) {
        unbalanced.add(sum.currency());
      }
    }
    boolean passed = unbalanced.isEmpty() && report.verified();
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("currencies", currencies);
    details.put("unbalanced_currencies", unbalanced);
    details.put("chain", chainDetails(report));

    boolean recorded = recorder.record(businessDate, timezone.id(), cutoff, count, passed, details);
    EodRun run = recorder.find(businessDate).orElseThrow();
    if (!recorded) {
      return new Outcome(run, snapshot.written(), false);
    }
    LedgerMetrics.counter(meters, RUNS_METRIC, "outcome", passed ? "passed" : "failed").increment();
    if (passed) {
      log.info("EOD {} passed ({} snapshots)", businessDate, count);
      if (exportProperties.afterEod()) {
        try {
          exports.start(businessDate, businessDate, ExportService.KINDS, ExportService.TRIGGER_EOD);
        } catch (RuntimeException e) {
          log.warn("EOD export of {} not started: {}", businessDate, e.toString());
        }
      }
    } else {
      log.error(
          "EOD {} integrity check FAILED (unbalanced currencies {}, chain verified {})",
          businessDate,
          unbalanced,
          report.verified());
    }
    return new Outcome(run, snapshot.written(), true);
  }

  @Override
  public Optional<LocalDate> lastClosed() {
    return recorder.lastClosed();
  }

  @Override
  public Optional<EodRun> find(LocalDate businessDate) {
    return recorder.find(businessDate);
  }

  private static Map<String, Object> chainDetails(ChainReport report) {
    Map<String, Object> chain = new LinkedHashMap<>();
    chain.put("verified", report.verified());
    chain.put("last_seq", report.lastSeq());
    chain.put("broken_seq", report.brokenSeq());
    chain.put("broken_transaction_id", report.brokenTransactionId());
    chain.put("reason", report.reason());
    return chain;
  }
}
