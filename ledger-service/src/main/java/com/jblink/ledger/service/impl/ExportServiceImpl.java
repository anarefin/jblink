package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.ExportStorage;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.ExportProperties;
import com.jblink.ledger.service.domain.CsvWriter;
import com.jblink.ledger.service.model.Export;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * CSV exports (jledger 17, D-117.2). {@link #start} records a {@code pending} row and hands the
 * work to a virtual thread, which marks it {@code running}, streams each kind through a {@link
 * CsvWriter} into a streamed {@link ExportStorage} upload ({@code <prefix>/<tenant>/<export
 * id>/<kind>.csv}) and marks it {@code done} with the keys and row counts, or {@code failed} with
 * the reason. Every read runs under the tenant's binding, so RLS scopes the export to that tenant.
 * The date range is the tenant's business dates: transactions created from {@code from} 00:00 to
 * {@code to + 1} 00:00 in the tenant's timezone, EOD snapshots of those business dates and ad hoc
 * snapshots taken in that window.
 */
@Service
public class ExportServiceImpl implements ExportService, DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(ExportServiceImpl.class);
  private static final int MAX_ERROR = 500;

  private final ExportJobs jobs;
  private final TenantService tenants;
  private final ObjectProvider<ExportStorage> storage;
  private final ExportProperties properties;
  private final Clock clock;
  private final ExecutorService async = Executors.newVirtualThreadPerTaskExecutor();

  ExportServiceImpl(
      ExportJobs jobs,
      TenantService tenants,
      ObjectProvider<ExportStorage> storage,
      ExportProperties properties,
      Clock clock) {
    this.jobs = jobs;
    this.tenants = tenants;
    this.storage = storage;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public Export start(LocalDate from, LocalDate to, List<String> kinds, String trigger) {
    String tenantId = TenantContext.require();
    if (from.isAfter(to)) {
      throw new ValidationException("from must not be after to");
    }
    if (ChronoUnit.DAYS.between(from, to) + 1 > properties.maxRangeDays()) {
      throw new ValidationException(
          "an export covers at most " + properties.maxRangeDays() + " days");
    }
    if (kinds.isEmpty()) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "kinds must not be empty");
    }
    for (String kind : kinds) {
      if (!KINDS.contains(kind)) {
        throw new ValidationException("unknown kind '" + kind + "'; use one of " + KINDS);
      }
    }
    List<String> distinct = List.copyOf(new LinkedHashSet<>(kinds));
    String id = "exp_" + UUID.randomUUID();
    jobs.insert(id, from, to, distinct, trigger);
    Runnable work = () -> async.execute(() -> run(tenantId, id));
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              work.run();
            }
          });
    } else {
      work.run();
    }
    return jobs.find(id).orElseThrow();
  }

  @Override
  public Export get(String exportId) {
    return jobs.findAny(exportId)
        .orElseThrow(() ->
            new NotFoundException(ErrorCode.GEN_NOT_FOUND, "export " + exportId + " not found"));
  }

  private void run(String tenantId, String id) {
    try {
      TenantContext.callAs(
          tenantId,
          () -> {
            export(tenantId, id);
            return null;
          });
    } catch (RuntimeException e) {
      log.warn("tenant {}: export {} failed: {}", tenantId, id, e.toString());
      try {
        TenantContext.callAs(
            tenantId,
            () -> {
              jobs.failed(id, reason(e), clock.instant());
              return null;
            });
      } catch (RuntimeException again) {
        log.warn(
            "tenant {}: export {} could not be marked failed: {}", tenantId, id, again.toString());
      }
    }
  }

  private void export(String tenantId, String id) {
    Export row = jobs.find(id).orElseThrow();
    jobs.running(id, clock.instant());
    ExportStorage store = storage.getIfAvailable();
    if (store == null) {
      throw new IllegalStateException("export storage is not configured");
    }
    ZoneId zone = ZoneId.of(tenants.get(tenantId).timezone());
    Instant fromAt = row.from().atStartOfDay(zone).toInstant();
    Instant toAt = row.to().plusDays(1).atStartOfDay(zone).toInstant();
    Map<String, String> keys = new LinkedHashMap<>();
    Map<String, Long> counts = new LinkedHashMap<>();
    for (String kind : row.kinds()) {
      String key = key(tenantId, id, kind);
      ExportStorage.Upload upload = store.open(key);
      try {
        long rows =
            jobs.write(kind, row.from(), row.to(), fromAt, toAt, new CsvWriter(upload.out()));
        upload.complete();
        keys.put(kind, key);
        counts.put(kind, rows);
      } catch (Exception e) {
        upload.abort();
        throw e instanceof RuntimeException r ? r : new IllegalStateException(e);
      }
    }
    jobs.done(id, keys, counts, clock.instant());
    log.info("tenant {}: export {} done, rows {}", tenantId, id, counts);
  }

  private String key(String tenantId, String id, String kind) {
    String prefix = properties.prefix().replaceAll("^/+|/+$", "");
    return (prefix.isEmpty() ? "" : prefix + "/") + tenantId + "/" + id + "/" + kind + ".csv";
  }

  private static String reason(Throwable e) {
    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    return message.length() > MAX_ERROR ? message.substring(0, MAX_ERROR) : message;
  }

  /** Stops taking exports and gives running ones a moment to finish. */
  @Override
  public void destroy() throws InterruptedException {
    async.shutdown();
    if (!async.awaitTermination(10, TimeUnit.SECONDS)) {
      log.warn("exports still running at shutdown");
      async.shutdownNow();
    }
  }
}
