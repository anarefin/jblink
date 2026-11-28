package com.jblink.ledger.service.model;

/**
 * One hook call to make (08 §2): the hook, the transaction it is about and the JSON {@code body}
 * {@code {transaction_id, hook_type, timestamp, data}}, rendered once so every attempt sends the
 * same bytes.
 */
public record HookCall(
    String tenantId, String hookId, HookType type, String transactionId, String body) {

  @Override
  public String toString() {
    return "HookCall[tenantId=" + tenantId + ", hookId=" + hookId + ", type=" + type + "]";
  }
}
