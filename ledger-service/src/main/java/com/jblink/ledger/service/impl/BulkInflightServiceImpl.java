package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BulkInflightService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.config.BulkInflightProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.BulkInflightCode;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkInflightOutcome;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * Bulk inflight commit and void (03 §7 IF-12; Jblink {@code BulkInflightUpdate}, {@code
 * queueBulkInflight}). Each item is exactly one {@link InflightService#act} with no reference, so
 * it gets the per-hold rules, locks (action lock, then balance locks), database transaction, child
 * row, outbox rows and metrics of a single action, and an id of another tenant is not found (RLS).
 *
 * <p>Items run on {@link BulkInflightProperties#workersFor} virtual-thread workers (4–16) of the
 * request, and every item holds one of the node's {@link BulkInflightProperties#permits} while it
 * runs, so all bulk requests together never use more connections than the JDBC pool has (04 §9).
 * Not {@code @Transactional}: an item's failure is its own result.
 */
@Service
public class BulkInflightServiceImpl implements BulkInflightService {

  static final String ITEM_METRIC = "ledger.inflight.bulk.items.total";
  static final String POOL_SIZE = "spring.datasource.hikari.maximum-pool-size";

  /** HikariCP's own default when the pool size is not configured. */
  private static final int HIKARI_DEFAULT_POOL = 10;

  private static final Logger log = LoggerFactory.getLogger(BulkInflightServiceImpl.class);

  private final InflightService inflight;
  private final BulkInflightProperties properties;
  private final Semaphore permits;
  private final MeterRegistry meters;

  public BulkInflightServiceImpl(
      InflightService inflight,
      BulkInflightProperties properties,
      Environment environment,
      ObjectProvider<MeterRegistry> meters) {
    this.inflight = inflight;
    this.properties = properties;
    this.permits =
        new Semaphore(
            properties.permits(
                environment.getProperty(POOL_SIZE, Integer.class, HIKARI_DEFAULT_POOL)));
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public BulkInflightOutcome act(
      InflightAction action, List<BulkInflightItem> items, boolean skipQueue) {
    String tenant =
        TenantContext.current()
            .orElseThrow(() ->
                new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
    if (items.isEmpty()) {
      throw new ValidationException(ErrorCode.TXN_BULK_EMPTY, "transactions cannot be empty");
    }
    if (items.size() > MAX_ITEMS) {
      throw new ValidationException(
          ErrorCode.TXN_BULK_LIMIT_EXCEEDED, "too many transactions; max is " + MAX_ITEMS);
    }
    BulkInflightOutcome.Result[] results = new BulkInflightOutcome.Result[items.size()];
    AtomicInteger next = new AtomicInteger();
    @Nullable Map<String, String> mdc = MDC.getCopyOfContextMap();
    int workers = properties.workersFor(items.size());
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int w = 0; w < workers; w++) {
        pool.execute(() -> {
          if (mdc != null) {
            MDC.setContextMap(mdc);
          }
          try {
            TenantContext.callAs(
                tenant,
                () -> {
                  for (int i = next.getAndIncrement();
                      i < items.size();
                      i = next.getAndIncrement()) {
                    results[i] = guarded(action, items.get(i), skipQueue);
                  }
                  return null;
                });
          } finally {
            MDC.clear();
          }
        });
      }
    }
    BulkInflightOutcome outcome = BulkInflightOutcome.of(Arrays.asList(results));
    log.info(
        "bulk inflight {} processed: {} items, {} succeeded, {} failed",
        action.wire(),
        items.size(),
        outcome.succeeded(),
        outcome.failed());
    return outcome;
  }

  /** One item under one of the node's permits (04 §9). */
  private BulkInflightOutcome.Result guarded(
      InflightAction action, BulkInflightItem item, boolean skipQueue) {
    try {
      permits.acquire();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return counted(
          action, failed(item, BulkInflightCode.INTERNAL_ERROR, ErrorEnvelope.INTERNAL_MESSAGE));
    }
    try {
      return counted(action, run(action, item, skipQueue));
    } finally {
      permits.release();
    }
  }

  private BulkInflightOutcome.Result run(
      InflightAction action, BulkInflightItem item, boolean skipQueue) {
    String id = item.transactionId();
    try {
      InflightActionResult result =
          inflight.act(
              new InflightActionRequest(
                  id, action, item.amount(), item.preciseAmount(), null, skipQueue));
      return result.queued()
          ? new BulkInflightOutcome.Result(
              id, BulkInflightOutcome.QUEUED, BulkInflightCode.QUEUED, null)
          : new BulkInflightOutcome.Result(id, BulkInflightOutcome.SUCCEEDED, null, null);
    } catch (LedgerException e) {
      if (!skipQueue && e.code() == ErrorCode.GEN_CONFLICT) {
        // IF-7: the one pending action per transaction is already there; accepted, as in Jblink.
        return new BulkInflightOutcome.Result(
            id,
            BulkInflightOutcome.QUEUED,
            BulkInflightCode.ALREADY_QUEUED,
            ErrorEnvelope.clientMessage(e));
      }
      return failed(item, BulkInflightCode.failure(e.code()), ErrorEnvelope.clientMessage(e));
    } catch (RuntimeException e) {
      log.error("bulk inflight {} item failed", action.wire(), e);
      return failed(item, BulkInflightCode.INTERNAL_ERROR, ErrorEnvelope.INTERNAL_MESSAGE);
    }
  }

  private static BulkInflightOutcome.Result failed(
      BulkInflightItem item, BulkInflightCode code, String message) {
    return new BulkInflightOutcome.Result(
        item.transactionId(), BulkInflightOutcome.FAILED, code, message);
  }

  private BulkInflightOutcome.Result counted(
      InflightAction action, BulkInflightOutcome.Result result) {
    BulkInflightCode code = result.code();
    LedgerMetrics.counter(
            meters,
            ITEM_METRIC,
            "action",
            action.wire(),
            "result",
            code == null ? BulkInflightOutcome.SUCCEEDED : code.name().toLowerCase(Locale.ROOT))
        .increment();
    return result;
  }
}
