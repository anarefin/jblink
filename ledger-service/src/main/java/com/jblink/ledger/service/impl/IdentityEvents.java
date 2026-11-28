package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.domain.WebhookEvents;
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

  private final OutboxWrites writes;

  IdentityEvents(OutboxWrites writes) {
    this.writes = writes;
  }

  long created(String identityId) {
    Map<String, Object> payload = OutboxWrites.payload(WebhookEvents.IDENTITY_CREATED);
    payload.put("identity_id", identityId);
    return writes.publish(
        writes.webhook(
            WebhookEvents.IDENTITY_CREATED, IDENTITY_AGGREGATE, identityId, payload, identityId));
  }
}
