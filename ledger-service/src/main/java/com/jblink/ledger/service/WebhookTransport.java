package com.jblink.ledger.service;

import com.jblink.ledger.service.model.WebhookTarget;

/**
 * Sends one webhook delivery over HTTP (08 §1; implemented in {@code ledger-integration}): a POST
 * of {@code body} to the target's URL, signed with its secret (07 §9) and carrying its headers.
 */
public interface WebhookTransport {

  /**
   * Posts {@code body} once.
   *
   * @return the HTTP status code of the response
   * @throws RuntimeException on an I/O error or timeout (no response)
   */
  int post(WebhookTarget target, String body);
}
