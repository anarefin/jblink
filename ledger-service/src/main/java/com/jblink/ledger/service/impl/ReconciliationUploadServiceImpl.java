package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.ExternalTransactionRow;
import com.jblink.ledger.persistence.repository.ExternalTransactionRepository;
import com.jblink.ledger.service.ReconciliationUploadService;
import com.jblink.ledger.service.domain.StatementParser;
import com.jblink.ledger.service.model.ExternalRecord;
import com.jblink.ledger.service.model.UploadResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores an external statement (08 §5.1) as {@code ledger_app} under RLS, in one transaction, in
 * JDBC batches of {@value ReconciliationUploadService#BATCH_SIZE}. Logs and metrics carry the
 * upload id and counts only, never statement contents (10 §6).
 */
@Service
@Transactional
public class ReconciliationUploadServiceImpl implements ReconciliationUploadService {

  static final String PROCESSING_FAILED = "Failed to process upload";
  static final String PRIMARY_KEY = "external_transactions_pkey";

  private static final Logger log = LoggerFactory.getLogger(ReconciliationUploadServiceImpl.class);

  private final ExternalTransactionRepository externals;
  private final IdGenerator ids;
  private final MeterRegistry meters;

  public ReconciliationUploadServiceImpl(
      ExternalTransactionRepository externals,
      IdGenerator ids,
      ObjectProvider<MeterRegistry> meters) {
    this.externals = externals;
    this.ids = ids;
    this.meters = meters.getIfAvailable(SimpleMeterRegistry::new);
  }

  @Override
  public UploadResult upload(String source, InputStream content, @Nullable String filename) {
    String uploadId = ids.next("upload");
    List<ExternalTransactionRow> batch = new ArrayList<>(BATCH_SIZE);
    long count;
    try {
      count =
          StatementParser.parse(
              content,
              filename,
              record -> {
                batch.add(row(record));
                if (batch.size() == BATCH_SIZE) {
                  flush(uploadId, source, batch);
                }
              });
      flush(uploadId, source, batch);
    } catch (DataAccessException e) {
      if (Constraints.violates(e, PRIMARY_KEY)) {
        throw new ValidationException(
            ErrorCode.RECON_UPLOAD_FAILED, "a statement id appears more than once in the file");
      }
      throw processingFailed(uploadId, e);
    } catch (UncheckedIOException e) {
      throw processingFailed(uploadId, e);
    }
    meters.counter("ledger.reconciliation.upload.records").increment((double) count);
    AuditLog.event("reconciliation_upload_stored")
        .with("tenant_id", TenantContext.current().orElse(null))
        .with("upload_id", uploadId)
        .with("record_count", count)
        .info();
    return new UploadResult(uploadId, count, source);
  }

  private void flush(String uploadId, String source, List<ExternalTransactionRow> batch) {
    externals.insert(uploadId, source, batch);
    batch.clear();
  }

  private ExternalTransactionRow row(ExternalRecord r) {
    String id = r.id();
    return new ExternalTransactionRow(
        id == null ? ids.next("ext") : id,
        r.amount(),
        r.reference(),
        r.currency(),
        r.description(),
        r.date());
  }

  private static InternalErrorException processingFailed(String uploadId, RuntimeException e) {
    // The driver's message can quote row values (PII): log the failure's type only.
    log.error(
        "reconciliation upload failed [upload_id={}, cause={}]", uploadId, e.getClass().getName());
    return new InternalErrorException(
        ErrorCode.RECON_UPLOAD_PROCESSING_FAILED, PROCESSING_FAILED, null, e);
  }
}
