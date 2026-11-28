package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.QueuedAmountsRepository;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.QueuedChecksProperties;
import com.jblink.ledger.service.domain.QueuedDebitRule;
import com.jblink.ledger.service.model.QueuedAmounts;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code queued_debit} term of the funds check (03 §6, §9; D-14). Called by {@link
 * TransactionWriter} inside the balance lock and its database transaction, so the sum is read under
 * the same lock that the worker takes to apply a queued debit. The sync path always subtracts it;
 * the worker only when {@code enable-queued-checks} is on for the tenant (globally, or in {@code
 * tenants.settings}, which wins), and then never counts the parent it is applying.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class QueuedDebits {

  /** The {@code tenants.settings} keys that override the global flag (02 §2.1, 09 §1). */
  static final String SETTING = "enable_queued_checks";

  static final String SETTING_KEBAB = "enable-queued-checks";

  /** How long a tenant's setting is cached per instance. */
  static final Duration SETTINGS_TTL = Duration.ofSeconds(30);

  private static final Logger log = LoggerFactory.getLogger(QueuedDebits.class);

  private record Cached(boolean enabled, Instant until) {}

  private final QueuedAmountsRepository repository;
  private final TenantService tenants;
  private final QueuedChecksProperties properties;
  private final Clock clock;
  private final Map<String, Cached> perTenant = new ConcurrentHashMap<>();

  public QueuedDebits(
      QueuedAmountsRepository repository,
      TenantService tenants,
      QueuedChecksProperties properties,
      Clock clock) {
    this.repository = repository;
    this.tenants = tenants;
    this.properties = properties;
    this.clock = clock;
  }

  /** What the funds check of {@code t} subtracts on {@code path}; zero when it does not apply. */
  public BigInteger forFundsCheck(PreparedTransaction t, TransactionApplier.Path path) {
    boolean worker = path == TransactionApplier.Path.WORKER;
    if (!QueuedDebitRule.applies(
        !worker, worker && enabledForBoundTenant(), t.allowOverdraft(), t.overdraftLimit())) {
      return BigInteger.ZERO;
    }
    String parent = t.parentTransaction();
    String excluded = worker && parent != null ? parent : "";
    return QueuedAmounts.parseAmount(repository.queuedDebit(t.source(), excluded), "debit");
  }

  /**
   * Whether the worker's funds check of {@code t} subtracts queued debits (a coalesced batch,
   * ticket 19, which then computes the term itself from {@link #pendingDebit}).
   */
  public boolean appliesOnWorker(PreparedTransaction t) {
    return QueuedDebitRule.applies(
        false, enabledForBoundTenant(), t.allowOverdraft(), t.overdraftLimit());
  }

  /** {@code queued_debit} of {@code balanceId} with nothing excluded. */
  public BigInteger pendingDebit(String balanceId) {
    return QueuedAmounts.parseAmount(repository.queuedDebit(balanceId, ""), "debit");
  }

  /** {@code queued_debit} and {@code queued_credit} of {@code balanceId} (05 §3 with_queued). */
  public QueuedAmounts amounts(String balanceId) {
    QueuedAmountsRepository.QueuedSums sums = repository.sums(balanceId);
    return QueuedAmounts.parse(sums.queuedDebit(), sums.queuedCredit());
  }

  private boolean enabledForBoundTenant() {
    String tenantId = TenantContext.current().orElse(null);
    if (tenantId == null) {
      return properties.enableQueuedChecks();
    }
    Instant now = clock.instant();
    Cached cached = perTenant.get(tenantId);
    if (cached != null && now.isBefore(cached.until())) {
      return cached.enabled();
    }
    boolean enabled = lookup(tenantId);
    perTenant.put(tenantId, new Cached(enabled, now.plus(SETTINGS_TTL)));
    return enabled;
  }

  private boolean lookup(String tenantId) {
    Map<String, Object> settings;
    try {
      settings = tenants.get(tenantId).settings();
    } catch (NotFoundException e) {
      return properties.enableQueuedChecks();
    } catch (RuntimeException e) {
      log.warn("tenant queued-checks lookup failed: {}", e.getClass().getSimpleName());
      return properties.enableQueuedChecks();
    }
    Object own =
        settings.containsKey(SETTING) ? settings.get(SETTING) : settings.get(SETTING_KEBAB);
    if (own instanceof Boolean b) {
      return b;
    }
    if (own instanceof String s && (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false"))) {
      return Boolean.parseBoolean(s);
    }
    return properties.enableQueuedChecks();
  }
}
