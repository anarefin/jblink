package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.IndexTask;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the search-index {@code INDEX} outbox events (08 §4, D-2) in the transaction that changes
 * the entity, so a ledger, balance or transaction reaches Typesense if and only if it commits. The
 * events name documents only; the indexer re-reads them from Postgres.
 *
 * <p>A metadata update writes a {@link IndexTask.Mode#REFRESH} event, deduplicated per tenant,
 * collection and id while one is undelivered (05 §9). Identities (ticket 29) and reconciliations
 * (tickets 35/36) call {@link #changed(String, String)} with their collection.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class SearchIndexEvents {

  static final String REFRESH_DEDUP_PREFIX = "index:refresh:";

  private final OutboxEventRepository outbox;
  private final OutboxProperties properties;
  private final ApplicationEventPublisher events;

  public SearchIndexEvents(
      OutboxEventRepository outbox, OutboxProperties properties, ApplicationEventPublisher events) {
    this.outbox = outbox;
    this.properties = properties;
    this.events = events;
  }

  /** A ledger was created or renamed; {@code ledgerId} as clients see it. */
  public void ledgerChanged(String ledgerId) {
    changed(SearchCollections.LEDGERS, ledgerId);
  }

  /** A balance was created. */
  public void balanceChanged(String balanceId) {
    changed(SearchCollections.BALANCES, balanceId);
  }

  /** A transaction row was written; its balances are indexed first. */
  public void transactionWritten(
      String transactionId, @Nullable String source, @Nullable String destination) {
    Set<String> balances = new LinkedHashSet<>();
    if (source != null) {
      balances.add(source);
    }
    if (destination != null) {
      balances.add(destination);
    }
    List<IndexTask.DocumentRef> dependencies = new ArrayList<>();
    balances.forEach(
        b -> dependencies.add(new IndexTask.DocumentRef(SearchCollections.BALANCES, b)));
    write(SearchCollections.TRANSACTIONS, transactionId, IndexTask.Mode.UPSERT, dependencies);
  }

  /** Any document of {@code collection} was created or changed. */
  public void changed(String collection, String id) {
    write(collection, id, IndexTask.Mode.UPSERT, List.of());
  }

  /** Re-index {@code (collection, id)} from Postgres, once per pending refresh. */
  public void refresh(String collection, String id) {
    write(collection, id, IndexTask.Mode.REFRESH, List.of());
  }

  /** 05 §9: a metadata update refreshes the entity's document. */
  @EventListener
  public void onMetadataUpdated(MetadataUpdated updated) {
    SearchCollections.forEntity(updated.entity())
        .ifPresent(collection -> refresh(collection, updated.entityId()));
  }

  private void write(
      String collection, String id, IndexTask.Mode mode, List<IndexTask.DocumentRef> dependencies) {
    IndexTask task = new IndexTask(TenantContext.require(), collection, id, mode, dependencies, 0);
    Long eventId;
    if (mode == IndexTask.Mode.REFRESH) {
      eventId =
          outbox.insertUnlessPending(
              OutboxEventType.INDEX.name(),
              collection,
              id,
              REFRESH_DEDUP_PREFIX + collection + ":" + id,
              task.toPayload(),
              properties.maxAttempts());
    } else {
      eventId =
          outbox.insert(
              OutboxEventType.INDEX.name(),
              collection,
              id,
              null,
              task.toPayload(),
              properties.maxAttempts());
    }
    if (eventId != null) {
      events.publishEvent(new OutboxEventsWritten(List.of(eventId)));
    }
  }
}
