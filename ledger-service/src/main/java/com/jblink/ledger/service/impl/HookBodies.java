package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.Transaction;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * The body of a hook call (08 §2; Jblink {@code HookPayload}): {@code {transaction_id, hook_type,
 * timestamp, data: <transaction>}}, the transaction in the API's snake_case shape as the webhook
 * bodies render it.
 */
final class HookBodies {

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  private HookBodies() {}

  static String render(HookType type, Transaction transaction, Instant now) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("transaction_id", transaction.transactionId());
    body.put("hook_type", type.name());
    body.put("timestamp", now.toString());
    body.put("data", transaction);
    return JSON.writeValueAsString(body);
  }
}
