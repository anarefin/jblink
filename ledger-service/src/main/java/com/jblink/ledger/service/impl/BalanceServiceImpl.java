package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceQueryRepository;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.IdentityRepository;
import com.jblink.ledger.persistence.repository.LedgerRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.domain.GeneralLedgerIds;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.NewBalance;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Balances (05 §3) under RLS in the bound tenant. Creation only inserts an empty row; amounts,
 * version and a not-yet-fixed precision are changed later by version-checked native updates (ticket
 * 08, A-8). The database enforces BAL-1..3 and D-10 itself.
 */
@Service
@Transactional
public class BalanceServiceImpl implements BalanceService {

  static final String NOT_FOUND = "Balance not found";
  static final String IDENTITY_NOT_FOUND = "Identity not found";
  static final String CREATED_METRIC = "ledger.balance.created.total";
  static final String UQ_INDICATOR_CURRENCY = "uq_indicator_currency";
  private static final String LEDGER_ID = "ledger_id";

  private final BalanceRepository balances;
  private final BalanceQueryRepository queries;
  private final LedgerRepository ledgerRows;
  private final IdentityRepository identityRows;
  private final LedgerService ledgers;
  private final IdGenerator ids;
  private final MeterRegistry meters;
  private final SearchIndexEvents searchIndex;
  private final LedgerEvents ledgerEvents;
  private final BalanceWriteRepository balanceWrites;

  public BalanceServiceImpl(
      BalanceRepository balances,
      BalanceQueryRepository queries,
      LedgerRepository ledgerRows,
      IdentityRepository identityRows,
      LedgerService ledgers,
      IdGenerator ids,
      ObjectProvider<MeterRegistry> meters,
      SearchIndexEvents searchIndex,
      LedgerEvents ledgerEvents,
      BalanceWriteRepository balanceWrites) {
    this.ledgerEvents = ledgerEvents;
    this.balanceWrites = balanceWrites;
    this.balances = balances;
    this.queries = queries;
    this.ledgerRows = ledgerRows;
    this.identityRows = identityRows;
    this.ledgers = ledgers;
    this.ids = ids;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
    this.searchIndex = searchIndex;
  }

  @Override
  public Balance create(NewBalance balance) {
    String tenant = TenantContext.require();
    String storedLedger = GeneralLedgerIds.toStored(balance.ledgerId(), tenant);
    if (balance.indicator() != null && !GeneralLedgerIds.PUBLIC_ID.equals(balance.ledgerId())) {
      throw new ValidationException(
          ErrorCode.BAL_VALIDATION_ERROR,
          "indicator is only allowed for General Ledger balances (ledger_id = general_ledger_id)");
    }
    // RLS hides other tenants' ledgers here; the foreign key alone would not, since referential
    // checks bypass row security.
    if (ledgerRows.findByLedgerId(storedLedger).isEmpty()) {
      throw new ValidationException(ErrorCode.GEN_BAD_REQUEST, "Invalid ledger ID");
    }
    // Same for the identity (ticket 29): its foreign key would accept another tenant's identity.
    if (balance.identityId() != null && !identityRows.existsByIdentityId(balance.identityId())) {
      throw new ValidationException(ErrorCode.GEN_BAD_REQUEST, "Invalid identity ID");
    }

    BalanceEntity entity = new BalanceEntity(ids.next("bln"), storedLedger, balance.currency());
    entity.setIdentityId(balance.identityId());
    entity.setIndicator(balance.indicator());
    entity.setPrecision(balance.precision());
    entity.setTrackFundLineage(balance.trackFundLineage());
    entity.setAllocationStrategy(balance.allocationStrategy());
    entity.setMetaData(balance.metaData());
    // Jledger 14 (D-114): the V114.1 trigger creates the shard rows with the balance.
    entity.setShardCount(balance.shardCount());
    BalanceEntity saved;
    try {
      saved = balances.saveAndFlush(entity);
    } catch (DataIntegrityViolationException e) {
      if (violates(e, UQ_INDICATOR_CURRENCY)) {
        throw new ConflictException(
            ErrorCode.GEN_CONFLICT,
            "Balance already exists for indicator '%s' and '%s'"
                .formatted(balance.indicator(), balance.currency()),
            null,
            e);
      }
      throw e;
    }
    LedgerMetrics.counter(meters, CREATED_METRIC).increment();
    searchIndex.balanceChanged(saved.getBalanceId());
    ledgerEvents.balanceCreated(saved.getBalanceId());
    AuditLog.event("balance_created")
        .with("tenant_id", tenant)
        .with("balance_id", saved.getBalanceId())
        .with(LEDGER_ID, GeneralLedgerIds.toPublic(saved.getLedgerId()))
        .info();
    return toModel(saved);
  }

  @Override
  @Transactional(readOnly = true)
  public Balance get(String balanceId, boolean includeLedger) {
    Balance balance =
        toModel(
            balances
                .findByBalanceId(balanceId)
                .orElseThrow(() -> new NotFoundException(ErrorCode.BAL_NOT_FOUND, NOT_FOUND)));
    return includeLedger ? balance.withLedger(ledgers.get(balance.ledgerId())) : balance;
  }

  @Override
  @Transactional(readOnly = true)
  public Balance getByIndicator(String indicator, String currency) {
    String generalLedger =
        GeneralLedgerIds.toStored(GeneralLedgerIds.PUBLIC_ID, TenantContext.require());
    return balances
        .findByLedgerIdAndIndicatorAndCurrency(generalLedger, indicator, currency)
        .map(BalanceServiceImpl::toModel)
        .orElseThrow(() -> new NotFoundException(ErrorCode.BAL_NOT_FOUND, NOT_FOUND));
  }

  @Override
  @Transactional(readOnly = true)
  public FilteredPage<Balance> list(FilterQuery query) {
    String tenant = TenantContext.require();
    FilterQuery stored = query.mapFilters(f -> GeneralLedgerIds.toStored(f, LEDGER_ID, tenant));
    List<Balance> page = queries.find(stored).stream().map(BalanceServiceImpl::toModel).toList();
    return new FilteredPage<>(page, query.includeCount() ? queries.count(stored) : null);
  }

  @Override
  public void updateIdentity(String balanceId, String identityId) {
    if (!identityRows.existsByIdentityId(identityId)) {
      throw new NotFoundException(ErrorCode.IDT_NOT_FOUND, IDENTITY_NOT_FOUND);
    }
    if (balanceWrites.updateIdentity(balanceId, identityId) == 0) {
      throw new NotFoundException(
          ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId));
    }
    // The balance document carries identity_id (ticket 33).
    searchIndex.balanceChanged(balanceId);
    AuditLog.event("balance_identity_updated")
        .with("balance_id", balanceId)
        .with("identity_id", identityId)
        .info();
  }

  private static boolean violates(Throwable e, String constraint) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof org.hibernate.exception.ConstraintViolationException c
          && constraint.equals(c.getConstraintName())) {
        return true;
      }
    }
    return false;
  }

  private static Balance toModel(BalanceEntity e) {
    return new Balance(
        e.getBalanceId(),
        GeneralLedgerIds.toPublic(e.getLedgerId()),
        e.getIdentityId(),
        e.getIndicator(),
        e.getCurrency(),
        e.getPrecision(),
        e.getBalance(),
        e.getCreditBalance(),
        e.getDebitBalance(),
        e.getInflightBalance(),
        e.getInflightCreditBalance(),
        e.getInflightDebitBalance(),
        e.getVersion(),
        e.isTrackFundLineage(),
        e.getAllocationStrategy(),
        e.getInflightExpiresAt(),
        Objects.requireNonNull(e.getCreatedAt(), "created_at"),
        e.getMetaData(),
        null,
        e.getShardCount());
  }
}
