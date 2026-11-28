package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.HookEntity;
import com.jblink.ledger.persistence.repository.HookRepository;
import com.jblink.ledger.service.HookCache;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.OutboundUrlPolicy;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.domain.HookRules;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.HooksChanged;
import com.jblink.ledger.service.model.NewHook;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link HookService} over {@code ledger.hooks} (02 §2.12) in the bound tenant. Every change
 * publishes {@link HooksChanged}, so the tenant's cached active hooks are evicted once it commits
 * ({@link HookCacheEviction}), and is written to the audit log with ids only (07 §11).
 */
@Service
@Transactional
public class HookServiceImpl implements HookService {

  static final String NOT_FOUND = "hook not found";

  private final HookRepository repository;
  private final TransactionQueryService transactions;
  private final ObjectProvider<HookCache> cache;
  private final ApplicationEventPublisher events;
  private final IdGenerator ids;
  private final Clock clock;
  private final ObjectProvider<OutboundUrlPolicy> urlPolicy;

  public HookServiceImpl(
      HookRepository repository,
      TransactionQueryService transactions,
      ObjectProvider<HookCache> cache,
      ApplicationEventPublisher events,
      IdGenerator ids,
      Clock clock,
      ObjectProvider<OutboundUrlPolicy> urlPolicy) {
    this.urlPolicy = urlPolicy;
    this.repository = repository;
    this.transactions = transactions;
    this.cache = cache;
    this.events = events;
    this.ids = ids;
    this.clock = clock;
  }

  @Override
  public Hook create(NewHook hook) {
    HookRules.Definition d = allowed(HookRules.validate(hook));
    HookEntity saved =
        repository.saveAndFlush(
            new HookEntity(
                ids.next("hook"),
                d.name(),
                d.url(),
                d.type().name(),
                d.active(),
                d.timeoutSeconds(),
                d.retryCount()));
    changed("hook.created", saved);
    return toModel(saved);
  }

  @Override
  public Hook update(String hookId, NewHook hook) {
    HookEntity row = load(hookId);
    HookRules.Definition d = allowed(HookRules.validate(hook));
    row.replace(d.name(), d.url(), d.type().name(), d.active(), d.timeoutSeconds(), d.retryCount());
    HookEntity saved = repository.saveAndFlush(row);
    changed("hook.updated", saved);
    return toModel(saved);
  }

  /** Items 7/10 (07 §10): the hook URL must be a public target; every call checks again. */
  private HookRules.Definition allowed(HookRules.Definition d) {
    OutboundUrlPolicy policy = urlPolicy.getIfAvailable();
    if (policy != null && !policy.allows(d.url())) {
      throw new ValidationException(
          ErrorCode.HOOK_INVALID, "url must be an http or https URL of a public host");
    }
    return d;
  }

  @Override
  @Transactional(readOnly = true)
  public Hook get(String hookId) {
    return toModel(load(hookId));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Hook> find(String hookId) {
    return repository.findByHookId(hookId).map(HookServiceImpl::toModel);
  }

  @Override
  @Transactional(readOnly = true)
  public List<Hook> list(@Nullable HookType type) {
    List<HookEntity> rows =
        type == null
            ? repository.findAllByOrderByIdAsc()
            : repository.findByTypeOrderByIdAsc(type.name());
    return rows.stream().map(HookServiceImpl::toModel).toList();
  }

  @Override
  public void delete(String hookId) {
    HookEntity row = load(hookId);
    repository.deleteByHookId(hookId);
    changed("hook.deleted", row);
  }

  @Override
  @Transactional(readOnly = true)
  public List<Hook> active(HookType type) {
    String tenant = TenantContext.require();
    HookCache c = cache.getIfAvailable();
    if (c != null) {
      Optional<List<Hook>> cached = c.get(tenant, type);
      if (cached.isPresent()) {
        return cached.get();
      }
    }
    List<Hook> found =
        repository.findActive(type.name()).stream().map(HookServiceImpl::toModel).toList();
    if (c != null) {
      c.put(tenant, type, found);
    }
    return found;
  }

  @Override
  public void recordRun(String hookId, boolean success) {
    repository.recordRun(hookId, clock.instant(), success);
  }

  @Override
  @Transactional(readOnly = true)
  public String body(HookType type, String transactionId) {
    return HookBodies.render(type, transactions.get(transactionId), clock.instant());
  }

  private HookEntity load(String hookId) {
    return repository
        .findByHookId(hookId)
        .orElseThrow(() -> new NotFoundException(ErrorCode.HOOK_NOT_FOUND, NOT_FOUND));
  }

  private void changed(String event, HookEntity row) {
    String tenant = TenantContext.require();
    events.publishEvent(new HooksChanged(tenant));
    AuditLog.event(event)
        .with("tenant_id", tenant)
        .with("hook_id", row.getHookId())
        .with("type", row.getType())
        .with("active", row.isActive())
        .info();
  }

  static Hook toModel(HookEntity e) {
    return new Hook(
        e.getHookId(),
        e.getName(),
        e.getUrl(),
        HookType.valueOf(e.getType()),
        e.isActive(),
        e.getTimeoutSeconds(),
        e.getRetryCount(),
        Objects.requireNonNullElse(e.getCreatedAt(), Instant.EPOCH),
        e.getLastRun(),
        e.getLastSuccess());
  }
}
