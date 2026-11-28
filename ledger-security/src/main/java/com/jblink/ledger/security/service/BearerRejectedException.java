package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.AuthenticationException;

/**
 * A validly signed JWT that still cannot act (07 §1): it resolves no known tenant ({@code
 * AUTH_MISSING_PRINCIPAL}) or its tenant is suspended ({@code TENANT_SUSPENDED}). Carries the
 * tenant and subject for the audit log, never the token.
 */
public final class BearerRejectedException extends AuthenticationException {

  private final ErrorCode code;
  private final String message;
  private final @Nullable String tenantId;
  private final String subject;

  public BearerRejectedException(
      ErrorCode code, String message, @Nullable String tenantId, String subject) {
    super(message);
    this.code = code;
    this.message = message;
    this.tenantId = tenantId;
    this.subject = subject;
  }

  public String message() {
    return message;
  }

  public ErrorCode code() {
    return code;
  }

  public @Nullable String tenantId() {
    return tenantId;
  }

  public String subject() {
    return subject;
  }
}
