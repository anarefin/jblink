package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * A queued inflight action (03 §7 IF-7; Jblink {@code queuedInflightResponse}): the still-INFLIGHT
 * hold's fields at the top level, plus {@code "queued": true}.
 */
@JsonPropertyOrder({"transaction", "queued"})
public final class QueuedInflightResponse {

  private final TransactionResponse transaction;

  public QueuedInflightResponse(TransactionResponse transaction) {
    this.transaction = transaction;
  }

  @JsonUnwrapped
  public TransactionResponse getTransaction() {
    return transaction;
  }

  public boolean isQueued() {
    return true;
  }
}
