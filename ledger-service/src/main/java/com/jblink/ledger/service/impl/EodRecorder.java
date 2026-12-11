package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.EodRunRepository;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.model.EodRun;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores an EOD run and emits its event in the same transaction (jledger 17): {@code
 * ledger.eod.completed} or {@code ledger.eod.integrity_failed}, ordered on aggregate {@value
 * #AGGREGATE}. A business date already recorded (another node got there first) emits nothing.
 */
@Component
@Transactional
class EodRecorder {

  static final String AGGREGATE = "eod_run";

  private final EodRunRepository runs;
  private final LedgerEventSink sink;

  EodRecorder(EodRunRepository runs, LedgerEventSink sink) {
    this.runs = runs;
    this.sink = sink;
  }

  @Transactional(readOnly = true)
  public Optional<EodRun> find(LocalDate businessDate) {
    return runs.find(businessDate).map(EodRecorder::toModel);
  }

  @Transactional(readOnly = true)
  public Optional<LocalDate> lastClosed() {
    return runs.lastClosed();
  }

  /**
   * Records the bound tenant's run.
   *
   * @return {@code false} when the business date was already recorded
   */
  @Transactional
  public boolean record(
      String tenantId,
      LocalDate businessDate,
      String timezone,
      Instant snapshotTime,
      int snapshots,
      boolean passed,
      Map<String, Object> details) {
    if (!runs.insert(businessDate, timezone, snapshotTime, snapshots, passed, details)) {
      return false;
    }
    String event = passed ? LedgerEventNames.EOD_COMPLETED : LedgerEventNames.EOD_INTEGRITY_FAILED;
    Map<String, Object> payload = OutboxWrites.payload(event);
    payload.put("tenant_id", tenantId);
    payload.put("business_date", businessDate.toString());
    payload.put("timezone", timezone);
    payload.put("snapshot_time", snapshotTime.toString());
    payload.put("snapshots", snapshots);
    payload.put("passed", passed);
    payload.put("details", details);
    sink.emit(event, AGGREGATE, businessDate.toString(), "eod:" + businessDate, payload);
    return true;
  }

  private static EodRun toModel(EodRunRepository.Row r) {
    return new EodRun(
        r.tenantId(),
        r.businessDate(),
        r.timezone(),
        r.snapshotTime(),
        r.snapshots(),
        r.passed(),
        r.details(),
        r.createdAt());
  }
}
