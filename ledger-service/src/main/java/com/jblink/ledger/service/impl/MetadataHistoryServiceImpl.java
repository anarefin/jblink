package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.persistence.repository.MetadataHistoryRepository;
import com.jblink.ledger.service.MetadataHistoryService;
import com.jblink.ledger.service.model.MetadataChange;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Metadata history reads (jledger 06) in one read-only transaction of the bound tenant: RLS hides
 * other tenants' entities, so they are not found.
 */
@Service
@Transactional(readOnly = true)
public class MetadataHistoryServiceImpl implements MetadataHistoryService {

  private final MetadataHistoryRepository history;

  public MetadataHistoryServiceImpl(MetadataHistoryRepository history) {
    this.history = history;
  }

  @Override
  public List<MetadataChange> history(Kind kind, String id, int limit, long offset) {
    MetadataHistoryRepository.Entity entity =
        switch (kind) {
          case LEDGER -> MetadataHistoryRepository.Entity.LEDGER;
          case BALANCE -> MetadataHistoryRepository.Entity.BALANCE;
          case TRANSACTION -> MetadataHistoryRepository.Entity.TRANSACTION;
        };
    if (!history.exists(entity, id)) {
      throw notFound(kind, id);
    }
    return history.page(entity, id, limit, offset).stream()
        .map(r ->
            new MetadataChange(
                r.id(),
                r.entityType(),
                r.entityId(),
                r.changedBy(),
                r.changedAt(),
                r.oldValue(),
                r.newValue()))
        .toList();
  }

  private static NotFoundException notFound(Kind kind, String id) {
    return switch (kind) {
      case LEDGER ->
          new NotFoundException(ErrorCode.LGR_NOT_FOUND, "ledger %s not found".formatted(id));
      case BALANCE ->
          new NotFoundException(ErrorCode.BAL_NOT_FOUND, "balance %s not found".formatted(id));
      case TRANSACTION ->
          new NotFoundException(ErrorCode.TXN_NOT_FOUND, "transaction %s not found".formatted(id));
    };
  }
}
