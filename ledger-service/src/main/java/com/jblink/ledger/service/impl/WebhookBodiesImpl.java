package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.WebhookBodies;
import com.jblink.ledger.service.domain.WebhookEvents;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link WebhookBodies} over the service models, serialized in the API's snake_case shape (not
 * through the web DTOs, which sit above this layer). Per event:
 *
 * <ul>
 *   <li>{@code transaction.*}: the transaction row named by {@code transaction_id};
 *   <li>{@code balance.created}, {@code ledger.created}, {@code identity.created}: the entity (an
 *       identity as stored, so a tokenized field is sent as its token);
 *   <li>{@code <entity>.metadata.updated}: the entity with the {@code meta_data} that update
 *       stored, plus its {@code event_id} and {@code timestamp} (Jblink {@code
 *       metadataUpdatedWebhookData}); when only child rows matched, the id and {@code meta_data};
 *   <li>a payload with its own {@code data} object (later features): that object;
 *   <li>anything else (the bulk events): the payload's other fields.
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class WebhookBodiesImpl implements WebhookBodies {

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final TransactionQueryService transactions;
  private final BalanceService balances;
  private final LedgerService ledgers;
  private final IdentityService identities;

  public WebhookBodiesImpl(
      TransactionQueryService transactions,
      BalanceService balances,
      LedgerService ledgers,
      IdentityService identities) {
    this.transactions = transactions;
    this.balances = balances;
    this.ledgers = ledgers;
    this.identities = identities;
  }

  @Override
  public String render(Map<String, Object> payload) {
    Object event = payload.get(LedgerEvents.EVENT);
    if (!(event instanceof String name) || name.isBlank()) {
      throw new IllegalArgumentException("the webhook payload names no event");
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("event", name);
    body.put("data", data(name, payload));
    return JSON.writeValueAsString(body);
  }

  private Object data(String event, Map<String, Object> payload) {
    if (payload.get("data") instanceof Map<?, ?> data) {
      return data;
    }
    if (event.endsWith(WebhookEvents.METADATA_UPDATED_SUFFIX)) {
      return metadata(payload);
    }
    if (event.startsWith(WebhookEvents.TRANSACTION_PREFIX)) {
      return transactions.get(required(payload, "transaction_id"));
    }
    if (event.equals(WebhookEvents.BALANCE_CREATED)) {
      return balances.get(required(payload, "balance_id"), false);
    }
    if (event.equals(WebhookEvents.LEDGER_CREATED)) {
      return ledgers.get(required(payload, "ledger_id"));
    }
    if (event.equals(WebhookEvents.IDENTITY_CREATED)) {
      return identities.get(required(payload, "identity_id"));
    }
    Map<String, Object> rest = new LinkedHashMap<>(payload);
    rest.remove(LedgerEvents.EVENT);
    return rest;
  }

  private Map<String, Object> metadata(Map<String, Object> payload) {
    String entity = required(payload, "entity");
    String id = required(payload, "entity_id");
    Object found;
    try {
      found = entity(entity, id);
    } catch (NotFoundException e) {
      found = null;
    }
    Map<String, Object> data;
    if (found == null) {
      data = new LinkedHashMap<>();
      data.put(entity + "_id", id);
    } else {
      data = new LinkedHashMap<>(JSON.convertValue(found, MAP));
    }
    if (payload.get("meta_data") instanceof Map<?, ?> metaData) {
      data.put("meta_data", metaData);
    }
    data.put("event_id", payload.get("event_id"));
    data.put("timestamp", payload.get("timestamp"));
    return data;
  }

  private @Nullable Object entity(String entity, String id) {
    return switch (entity) {
      case "transaction" -> transactions.get(id);
      case "balance" -> balances.get(id, false);
      case "ledger" -> ledgers.get(id);
      case "identity" -> identities.get(id);
      default -> null;
    };
  }

  private static String required(Map<String, Object> payload, String key) {
    Object value = payload.get(key);
    if (value == null) {
      throw new IllegalArgumentException("the webhook payload has no " + key);
    }
    return value.toString();
  }
}
