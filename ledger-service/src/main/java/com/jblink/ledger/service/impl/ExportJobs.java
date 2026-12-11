package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.repository.ExportRepository;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.ExportStorage;
import com.jblink.ledger.service.config.ExportProperties;
import com.jblink.ledger.service.domain.CsvWriter;
import com.jblink.ledger.service.model.Export;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transactional steps of an export (jledger 17): its row's status changes, each in its own
 * transaction, and the streamed reads, each in one read-only transaction so the cursor streams
 * {@code FETCH_SIZE} rows at a time.
 */
@Component
@Transactional
class ExportJobs {

  private final ExportRepository exports;
  private final ObjectProvider<ExportStorage> storage;
  private final ExportProperties properties;

  ExportJobs(
      ExportRepository exports,
      ObjectProvider<ExportStorage> storage,
      ExportProperties properties) {
    this.exports = exports;
    this.storage = storage;
    this.properties = properties;
  }

  @Transactional
  public void insert(String id, LocalDate from, LocalDate to, List<String> kinds, String trigger) {
    exports.insert(id, from, to, kinds, trigger);
  }

  @Transactional(readOnly = true)
  public Optional<Export> find(String id) {
    return exports.find(id).map(this::toModel);
  }

  /** Any tenant's export, over the {@code ledger_admin} pool. */
  @Transactional(transactionManager = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public Optional<Export> findAny(String id) {
    return exports.findAny(id).map(this::toModel);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean running(String id, Instant at) {
    return exports.markRunning(id, at);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean done(String id, Map<String, String> keys, Map<String, Long> counts, Instant at) {
    return exports.markDone(id, keys, counts, at);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public List<String> failStale(Instant before, String error, Instant at) {
    return exports.failStale(before, error, at);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void failed(String id, String error, Instant at) {
    exports.markFailed(id, error, at);
  }

  /**
   * Writes the header and every row of {@code kind} to {@code csv}.
   *
   * @return the data rows written
   */
  @Transactional(readOnly = true)
  public long write(
      String kind, LocalDate from, LocalDate to, Instant fromAt, Instant toAt, CsvWriter csv) {
    long rows;
    if (ExportService.TRANSACTIONS.equals(kind)) {
      csv.header(ExportRepository.TRANSACTION_COLUMNS);
      rows = exports.streamTransactions(fromAt, toAt, csv::row);
    } else {
      csv.header(ExportRepository.SNAPSHOT_COLUMNS);
      rows = exports.streamSnapshots(from, to, fromAt, toAt, csv::row);
    }
    csv.flush();
    return rows;
  }

  private Export toModel(ExportRepository.Row r) {
    ExportStorage store = storage.getIfAvailable();
    return new Export(
        r.exportId(),
        r.tenantId(),
        r.from(),
        r.to(),
        r.kinds(),
        r.trigger(),
        r.status(),
        store == null ? properties.bucket() : store.bucket(),
        r.objectKeys(),
        r.rowCounts(),
        r.error(),
        r.createdAt(),
        r.startedAt(),
        r.completedAt());
  }
}
