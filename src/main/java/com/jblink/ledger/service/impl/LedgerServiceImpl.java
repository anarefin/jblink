package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.actor.ActorContext;
import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.LedgerEntity;
import com.jblink.ledger.persistence.repository.LedgerQueryRepository;
import com.jblink.ledger.persistence.repository.LedgerRepository;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewLedger;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Ledgers (05 §2), over {@code ledger_app}. */
@Service
@Transactional
public class LedgerServiceImpl implements LedgerService {

  static final String NOT_FOUND = "Ledger not found";
  static final String LEDGER_ID = "ledger_id";

  private final LedgerRepository ledgers;
  private final LedgerQueryRepository queries;
  private final IdGenerator ids;
  private final LedgerEvents ledgerEvents;

  public LedgerServiceImpl(
      LedgerRepository ledgers,
      LedgerQueryRepository queries,
      IdGenerator ids,
      LedgerEvents ledgerEvents) {
    this.ledgerEvents = ledgerEvents;
    this.ledgers = ledgers;
    this.queries = queries;
    this.ids = ids;
  }

  @Override
  public Ledger create(NewLedger ledger) {
    LedgerEntity entity = new LedgerEntity(ids.next("ldg"), ledger.name());
    entity.setMetaData(ledger.metaData());
    LedgerEntity saved = ledgers.saveAndFlush(entity);
    Ledger created = toModel(saved);
    ledgerEvents.ledgerCreated(created);
    AuditLog.event("ledger_created")
        .with("actor", ActorContext.current().orElse(null))
        .with(LEDGER_ID, saved.getLedgerId())
        .info();
    return created;
  }

  @Override
  @Transactional(readOnly = true)
  public Ledger get(String ledgerId) {
    return toModel(load(ledgerId));
  }

  @Override
  public Ledger rename(String ledgerId, String name) {
    LedgerEntity entity = load(ledgerId);
    entity.setName(name);
    Ledger renamed = toModel(ledgers.saveAndFlush(entity));
    return renamed;
  }

  @Override
  @Transactional(readOnly = true)
  public FilteredPage<Ledger> list(FilterQuery query) {
    List<Ledger> page = queries.find(query).stream().map(LedgerServiceImpl::toModel).toList();
    return new FilteredPage<>(page, query.includeCount() ? queries.count(query) : null);
  }

  private LedgerEntity load(String ledgerId) {
    return ledgers
        .findByLedgerId(ledgerId)
        .orElseThrow(() -> new NotFoundException(ErrorCode.LGR_NOT_FOUND, NOT_FOUND));
  }

  private static Ledger toModel(LedgerEntity e) {
    return new Ledger(
        e.getLedgerId(),
        e.getName(),
        Objects.requireNonNull(e.getCreatedAt(), "created_at"),
        e.getMetaData());
  }
}
