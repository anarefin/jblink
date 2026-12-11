package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.entity.BalanceMonitorRow;
import com.jblink.ledger.persistence.repository.BalanceMonitorRepository;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.service.BalanceMonitorCache;
import com.jblink.ledger.service.BalanceMonitorService;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.domain.MonitorConditions;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.BalanceMonitorPatch;
import com.jblink.ledger.service.model.BalanceMonitorsChanged;
import com.jblink.ledger.service.model.NewBalanceMonitor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link BalanceMonitorService} under RLS in the bound tenant (ticket 28), a port of Jblink {@code
 * balance.go:79-172, 396-577} and {@code database/balance.go:1106-1520}.
 *
 * <p>Evaluation differs from Jblink in one way that 08 §3 asks for: the edge CAS and the {@code
 * balance.monitor} event commit in one database transaction, so there is no "release the state if
 * the webhook could not be queued" step (jledger ticket 03 removed webhooks). A failure rolls both
 * back and the {@code MONITOR_EVAL} event is retried.
 */
@Service
@Transactional
public class BalanceMonitorServiceImpl implements BalanceMonitorService {

  static final String FIRED_METRIC = "ledger.monitor.fired.total";
  static final String EVALUATED_METRIC = "ledger.monitor.evaluations.total";

  private static final Logger log = LoggerFactory.getLogger(BalanceMonitorServiceImpl.class);
  private static final String NOT_A_VALID_VALUE = "must be a valid value";

  private final BalanceMonitorRepository monitors;
  private final BalanceRepository balances;
  private final BalanceMonitorCache cache;
  private final LedgerEvents ledgerEvents;
  private final ApplicationEventPublisher events;
  private final IdGenerator ids;
  private final MeterRegistry meters;

  public BalanceMonitorServiceImpl(
      BalanceMonitorRepository monitors,
      BalanceRepository balances,
      BalanceMonitorCache cache,
      LedgerEvents ledgerEvents,
      ApplicationEventPublisher events,
      IdGenerator ids,
      ObjectProvider<MeterRegistry> meters) {
    this.monitors = monitors;
    this.balances = balances;
    this.cache = cache;
    this.ledgerEvents = ledgerEvents;
    this.events = events;
    this.ids = ids;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public BalanceMonitor create(NewBalanceMonitor m) {
    String trigger = trigger(m.trigger());
    validate(m.field(), m.operator(), m.value(), m.precision());
    requireBalance(m.balanceId());
    BalanceMonitorRow row =
        monitors.insert(
            ids.next("mon"),
            m.balanceId(),
            m.field(),
            m.operator(),
            m.value(),
            m.precision(),
            MonitorConditions.preciseValue(m.value(), m.precision()),
            m.description(),
            m.callBackUrl(),
            trigger);
    changed(Set.of(row.balanceId()));
    return toModel(row);
  }

  @Override
  @Transactional(readOnly = true)
  public BalanceMonitor get(String monitorId) {
    return toModel(find(monitorId));
  }

  @Override
  @Transactional(readOnly = true)
  public List<BalanceMonitor> list() {
    return monitors.findAll().stream().map(BalanceMonitorServiceImpl::toModel).toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<BalanceMonitor> listByBalance(String balanceId) {
    return monitors.findByBalanceId(balanceId).stream()
        .map(BalanceMonitorServiceImpl::toModel)
        .toList();
  }

  /** Jblink {@code UpdateMonitor} (balance.go:466), field for field. */
  @Override
  public boolean update(String monitorId, BalanceMonitorPatch p) {
    BalanceMonitorRow prev = find(monitorId);
    String balanceId = orElse(p.balanceId(), prev.balanceId());
    if (!balanceId.equals(prev.balanceId())) {
      requireBalance(balanceId);
    }
    String description = p.descriptionSent() ? p.description() : prev.description();
    String field = orElse(p.field(), prev.field());
    String operator = orElse(p.operator(), prev.operator());
    BigDecimal sent = p.value();
    // The official Go SDK sends value 0 with empty field and operator keys on a rename.
    boolean sdkZero =
        p.valueSent()
            && sent != null
            && sent.signum() == 0
            && p.fieldSent()
            && blank(p.field())
            && p.operatorSent()
            && blank(p.operator());
    boolean valueOmitted = !p.valueSent() || sent == null || sdkZero;
    long incomingPrecision = p.precision() == null ? 0 : p.precision();
    long precision = incomingPrecision == 0 || valueOmitted ? prev.precision() : incomingPrecision;
    boolean precisionUnchanged =
        valueOmitted && incomingPrecision != 0 && incomingPrecision != prev.precision();
    BigDecimal value = valueOmitted || sent == null ? prev.value() : sent;
    String trigger = blank(p.trigger()) ? prev.trigger() : trigger(p.trigger());
    validate(field, operator, value, precision);

    int rows =
        monitors.update(
            monitorId,
            balanceId,
            field,
            operator,
            value,
            precision,
            MonitorConditions.preciseValue(value, precision),
            description,
            trigger);
    if (rows == 0) {
      throw notFound(monitorId);
    }
    changed(new LinkedHashSet<>(List.of(prev.balanceId(), balanceId)));
    return precisionUnchanged;
  }

  @Override
  public void delete(String monitorId) {
    BalanceMonitorRow prev = find(monitorId);
    if (monitors.delete(monitorId) == 0) {
      throw notFound(monitorId);
    }
    changed(Set.of(prev.balanceId()));
  }

  @Override
  public int evaluate(BalanceSnapshot balance) {
    int fired = 0;
    for (BalanceMonitor m : monitorsOf(balance.balanceId())) {
      boolean met =
          MonitorConditions.holds(
              m.condition().field(),
              m.condition().operator(),
              m.condition().preciseValue(),
              balance);
      if (MonitorConditions.LEVEL.equals(m.trigger())) {
        if (met) {
          fire(m, balance);
          fired++;
        }
        continue;
      }
      // Edge: the CAS on the balance version decides, never the cached state.
      Optional<Boolean> replaced =
          monitors.transition(m.monitorId(), balance.balanceId(), met, balance.version());
      if (met && replaced.isPresent() && !replaced.get()) {
        fire(m.withConditionState(true), balance);
        fired++;
      }
    }
    LedgerMetrics.counter(meters, EVALUATED_METRIC).increment();
    return fired;
  }

  private void fire(BalanceMonitor m, BalanceSnapshot balance) {
    ledgerEvents.balanceMonitor(m, balance);
    LedgerMetrics.counter(meters, FIRED_METRIC, "trigger", m.trigger()).increment();
    log.debug(
        "monitor {} fired on balance {} version {}",
        m.monitorId(),
        balance.balanceId(),
        balance.version());
  }

  /** The balance's monitors from the cache, else the database (then cached for 5 minutes). */
  private List<BalanceMonitor> monitorsOf(String balanceId) {
    String tenant = TenantContext.require();
    Optional<List<BalanceMonitor>> cached;
    try {
      cached = cache.get(tenant, balanceId);
    } catch (RuntimeException e) {
      cached = Optional.empty();
    }
    if (cached.isPresent()) {
      return cached.get();
    }
    List<BalanceMonitor> loaded = listByBalance(balanceId);
    try {
      cache.put(tenant, balanceId, loaded);
    } catch (RuntimeException e) {
      log.warn("monitor cache write failed: {}", e.getClass().getSimpleName());
    }
    return loaded;
  }

  private void changed(Set<String> balanceIds) {
    events.publishEvent(new BalanceMonitorsChanged(TenantContext.require(), balanceIds));
  }

  private BalanceMonitorRow find(String monitorId) {
    return monitors.findByMonitorId(monitorId).orElseThrow(() -> notFound(monitorId));
  }

  private void requireBalance(String balanceId) {
    if (balances.findByBalanceId(balanceId).isEmpty()) {
      throw new NotFoundException(
          ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId));
    }
  }

  private static void validate(String field, String operator, BigDecimal value, long precision) {
    if (!MonitorConditions.isField(field)) {
      throw invalid("field: " + NOT_A_VALID_VALUE + ".");
    }
    if (!MonitorConditions.isOperator(operator)) {
      throw invalid("operator: " + NOT_A_VALID_VALUE + ".");
    }
    if (precision < 1) {
      throw invalid("precision: must be a positive integer.");
    }
    if (!Money.isBounded(value)
        || MonitorConditions.preciseValue(value, precision).abs().toString().length()
            > Money.MAX_INTEGER_DIGITS) {
      throw invalid("value: is out of range.");
    }
  }

  private static String trigger(@Nullable String trigger) {
    try {
      return MonitorConditions.trigger(blank(trigger) ? null : trigger);
    } catch (IllegalArgumentException e) {
      throw invalid(e.getMessage());
    }
  }

  private static ValidationException invalid(@Nullable String message) {
    return new ValidationException(
        ErrorCode.GEN_VALIDATION_ERROR, message == null ? "invalid monitor" : message);
  }

  private static NotFoundException notFound(String monitorId) {
    return new NotFoundException(
        ErrorCode.BAL_MONITOR_NOT_FOUND, "Monitor with ID '%s' not found".formatted(monitorId));
  }

  private static String orElse(@Nullable String sent, String stored) {
    return sent == null || sent.isEmpty() ? stored : sent;
  }

  private static boolean blank(@Nullable String s) {
    return s == null || s.isEmpty();
  }

  static BalanceMonitor toModel(BalanceMonitorRow r) {
    BigInteger precise = r.preciseValue();
    return new BalanceMonitor(
        r.monitorId(),
        r.balanceId(),
        r.description(),
        r.createdAt(),
        new BalanceMonitor.Condition(r.field(), r.operator(), r.value(), r.precision(), precise),
        r.trigger(),
        MonitorConditions.EDGE.equals(r.trigger()) ? r.conditionState() : null);
  }
}
