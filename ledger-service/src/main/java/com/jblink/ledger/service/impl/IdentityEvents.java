package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.domain.LedgerEventNames;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Identity events (ticket 29): {@code identity.created}. Its metadata updates go through {@link
 * TransactionEvents#metadataUpdated} on the same aggregate.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class IdentityEvents {

  static final String IDENTITY_AGGREGATE = "identity";

  private final LedgerEventSink sink;

  IdentityEvents(LedgerEventSink sink) {
    this.sink = sink;
  }

  void created(String identityId) {
    Map<String, Object> payload = OutboxWrites.payload(LedgerEventNames.IDENTITY_CREATED);
    payload.put("identity_id", identityId);
    sink.emit(
        LedgerEventNames.IDENTITY_CREATED,
        IDENTITY_AGGREGATE,
        identityId,
        LedgerEventNames.IDENTITY_CREATED + ":" + identityId,
        payload);
  }
}
