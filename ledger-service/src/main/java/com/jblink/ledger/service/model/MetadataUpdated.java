package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Published inside the transaction of each metadata update (05 §9). Tickets 26 (ledger event {@code
 * <entity>.metadata.updated}) and 33 (index refresh) listen after commit.
 *
 * @param entity {@code ledger}, {@code balance} or {@code transaction}, as in the event name
 * @param patch the keys this update applied (Jblink's {@code meta_data_patch})
 * @param metaData the merged {@code meta_data} this update stored
 */
public record MetadataUpdated(
    String tenantId,
    String entity,
    String entityId,
    Map<String, Object> patch,
    Map<String, Object> metaData) {

  public MetadataUpdated {
    patch = Collections.unmodifiableMap(new LinkedHashMap<>(patch));
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  /** The webhook event name, such as {@code ledger.metadata.updated}. */
  public String eventName() {
    return entity + ".metadata.updated";
  }
}
