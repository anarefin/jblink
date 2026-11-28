package com.jblink.ledger.web.dto.response;

/** {@code POST /admin/tenants/{id}/rotate-master-key} (07 §1). */
public record MasterKeyResponse(String masterKey) {

  @Override
  public String toString() {
    return "MasterKeyResponse[]";
  }
}
