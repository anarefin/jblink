package com.jblink.ledger.service;

import java.util.Map;

/**
 * Renders the body of a webhook (08 §1): {@code {"event": "<name>", "data": <entity JSON>}}. The
 * {@code WEBHOOK} outbox rows carry the event name and the entity's id; this reads the committed
 * entity in the bound tenant. The webhook dispatcher renders once and freezes the result on the
 * delivery queue, so every delivery attempt sends the same bytes.
 */
public interface WebhookBodies {

  /**
   * The JSON body of the event {@code payload} describes.
   *
   * @throws IllegalArgumentException if the payload names no event
   * @throws com.jblink.ledger.common.exception.NotFoundException if its entity is not found
   */
  String render(Map<String, Object> payload);
}
