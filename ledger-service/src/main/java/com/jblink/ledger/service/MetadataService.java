package com.jblink.ledger.service;

import java.util.Map;

/**
 * {@code POST /{entity-id}/metadata} (05 §9, ID-4), a port of Jblink {@code UpdateMetadata}. The
 * merge runs in the database, so concurrent updates to one entity keep each other's keys. Each
 * committed update publishes a {@link com.jblink.ledger.service.model.MetadataUpdated} event, the
 * hook for the {@code <entity>.metadata.updated} ledger event (ticket 26) and the index refresh
 * (33).
 */
public interface MetadataService {

  /**
   * Shallow-merges {@code patch} over the entity's stored {@code meta_data}, new keys winning. A
   * transaction ignores the server-owned flags {@code inflight}, {@code atomic}, {@code
   * allow_overdraft} and {@code overdraft_limit} (D-9, 03 §15), and the patch also reaches the rows
   * whose parent it is, as in Jblink. {@code patch} is never modified.
   *
   * @return the merged {@code meta_data} as stored
   * @throws com.jblink.ledger.common.exception.ValidationException {@code META_INVALID_ENTITY_ID}
   *     or {@code META_UNSUPPORTED_ENTITY}
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code META_ENTITY_NOT_FOUND}
   */
  Map<String, Object> update(String entityId, Map<String, Object> patch);
}
