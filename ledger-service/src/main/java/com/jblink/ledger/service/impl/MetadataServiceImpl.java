package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.MetadataRepository;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.domain.MetadataEntities;
import com.jblink.ledger.service.model.MetadataUpdated;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Metadata merges (05 §9) in one database statement each, under RLS: an entity of another tenant is
 * not found. The audit line carries identifiers and the number of keys, never values.
 */
@Service
@Transactional
public class MetadataServiceImpl implements MetadataService {

  static final String NOT_FOUND = "entity not found";

  private final MetadataRepository metadata;
  private final ApplicationEventPublisher events;

  public MetadataServiceImpl(MetadataRepository metadata, ApplicationEventPublisher events) {
    this.metadata = metadata;
    this.events = events;
  }

  @Override
  public Map<String, Object> update(String entityId, Map<String, Object> patch) {
    MetadataEntities.Type type = MetadataEntities.typeOf(entityId);
    String tenant = tenant();
    Map<String, Object> applied = MetadataEntities.patchFor(type, patch);
    Map<String, Object> merged =
        switch (type) {
          case LEDGER -> found(metadata.mergeLedger(entityId, applied));
          case BALANCE -> found(metadata.mergeBalance(entityId, applied));
          case TRANSACTION -> {
            Map<String, Map<String, Object>> rows = metadata.mergeTransaction(entityId, applied);
            if (rows.isEmpty()) {
              throw notFound();
            }
            // Only child rows matched (a sync split's legs name a parent that is not stored):
            // like Blnk, answer with the patch that was applied.
            yield rows.getOrDefault(entityId, applied);
          }
        };
    String entity = type.name().toLowerCase(java.util.Locale.ROOT);
    events.publishEvent(new MetadataUpdated(tenant, entity, entityId, applied, merged));
    AuditLog.event("metadata_updated")
        .with("tenant_id", tenant)
        .with("entity", entity)
        .with("entity_id", entityId)
        .with("keys", applied.size())
        .info();
    return merged;
  }

  private static Map<String, Object> found(Optional<Map<String, Object>> merged) {
    return merged.orElseThrow(MetadataServiceImpl::notFound);
  }

  private static NotFoundException notFound() {
    return new NotFoundException(ErrorCode.META_ENTITY_NOT_FOUND, NOT_FOUND);
  }

  private static String tenant() {
    return TenantContext.current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }
}
