package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.ExportStorage;
import com.jblink.ledger.service.config.ExportProperties;
import com.jblink.ledger.service.domain.CsvWriter;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Export;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * CsvWriter} into a streamed {@link ExportStorage} upload ({@code <prefix>/<export id>/<kind>.csv})
 * and marks it {@code done} with the keys and row counts, or {@code failed} with the reason. The
 * date range is business dates: transactions created from {@code from} 00:00 to {@code to + 1}
 * 00:00 in the {@link BusinessTimezone}, EOD snapshots of those business dates and ad hoc snapshots
 * taken in that window.
 */
@Service
public class ExportServiceImpl implements ExportService, DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(ExportServiceImpl.class);
  private static final int MAX_ERROR = 500;

  /** Counter: exports that failed, tagged {@code reason} {@code error} or {@code stale}. */
  public static final String FAILED_METRIC = "ledger.export.failed";

  static final String STALE_ERROR = "export did not finish in time (its node stopped?)";

  private final ExportJobs jobs;
  private final BusinessTimezone timezone;
  private final ObjectProvider<ExportStorage> storage;
  private final ExportProperties properties;
  private final Clock clock;
  private final IdGenerator ids;
  private final MeterRegistry meters;
  private final ExecutorService async = Executors.newVirtualThreadPerTaskExecutor();

  ExportServiceImpl(
      ExportJobs jobs,
      BusinessTimezone timezone,
      ObjectProvider<ExportStorage> storage,
      ExportProperties properties,
      Clock clock,
      IdGenerator ids,
      ObjectProvider<MeterRegistry> meters) {
    this.jobs = jobs;
    this.timezone = timezone;
    this.storage = storage;
    this.properties = properties;
    this.clock = clock;
    this.ids = ids;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public int failStale() {
    Instant now = clock.instant();
    List<String> stale = jobs.failStale(now.minus(properties.staleAfter()), STALE_ERROR, now);
    for (String id : stale) {
      log.warn("export {} marked failed: stale", id);
      failed("stale");
    }
    return stale.size();
  }

  /** Counts one failed export. */
  private void failed(String reason) {
    LedgerMetrics.counter(meters, FAILED_METRIC, "reason", reason).increment();
  }

  @Override
  public Export start(LocalDate from, LocalDate to, List<String> kinds, String trigger) {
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
    String id = ids.next("exp");
    jobs.insert(id, from, to, distinct, trigger);
    Runnable work = () -> async.execute(() -> run(id));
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
    return jobs.find(exportId)
        .orElseThrow(() ->
            new NotFoundException(ErrorCode.GEN_NOT_FOUND, "export " + exportId + " not found"));
  }

  private void run(String id) {
    try {
      export(id);
    } catch (RuntimeException e) {
      log.warn("export {} failed: {}", id, e.toString());
      try {
        failed("error");
        jobs.failed(id, reason(e), clock.instant());
      } catch (RuntimeException again) {
        log.warn("export {} could not be marked failed: {}", id, again.toString());
      }
    }
  }

  private void export(String id) {
    Export row = jobs.find(id).orElseThrow();
    if (!jobs.running(id, clock.instant())) {
      log.warn("export {} is no longer pending, not run", id);
      return;
    }
    ExportStorage store = storage.getIfAvailable();
    if (store == null) {
      throw new IllegalStateException("export storage is not configured");
    }
    // The same cut as the EOD snapshots: business date D ends at BusinessTimezone.endOf(D).
    Instant fromAt = timezone.startOf(row.from());
    Instant toAt = timezone.endOf(row.to());
    Map<String, String> keys = new LinkedHashMap<>();
    Map<String, Long> counts = new LinkedHashMap<>();
    for (String kind : row.kinds()) {
      String key = key(id, kind);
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
    if (!jobs.done(id, keys, counts, clock.instant())) {
      log.warn("export {} finished after it was marked failed as stale", id);
      return;
    }
    log.info("export {} done, rows {}", id, counts);
  }

  private String key(String id, String kind) {
    String prefix = properties.prefix().replaceAll("^/+|/+$", "");
    return (prefix.isEmpty() ? "" : prefix + "/") + id + "/" + kind + ".csv";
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
