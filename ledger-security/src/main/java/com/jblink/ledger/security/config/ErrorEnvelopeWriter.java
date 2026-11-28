package com.jblink.ledger.security.config;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.security.service.ScopeAuthorizationManager;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes security failures in the Blnk error envelope (06 §1, §2) and records each one in the audit
 * log (07 §11), for the entry point, the access-denied handler and the authentication filters.
 */
public final class ErrorEnvelopeWriter {

  public static final String AUTHENTICATION_REQUIRED = "authentication required";
  public static final String INSUFFICIENT_PERMISSIONS = "insufficient permissions";

  private final JsonMapper json;

  public ErrorEnvelopeWriter(JsonMapper json) {
    this.json = json;
  }

  AuthenticationEntryPoint entryPoint() {
    return (request, response, e) ->
        reject(request, response, ErrorCode.AUTH_MISSING_API_KEY, AUTHENTICATION_REQUIRED);
  }

  /** A scope-table refusal (07 §5) keeps its own code and message. */
  AccessDeniedHandler accessDeniedHandler() {
    return (request, response, e) -> {
      if (e instanceof AuthorizationDeniedException denied
          && denied.getAuthorizationResult() instanceof ScopeAuthorizationManager.ScopeDenied s) {
        reject(request, response, s.code(), s.message());
      } else {
        reject(
            request, response, ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, INSUFFICIENT_PERMISSIONS);
      }
    };
  }

  /** Audits the failure (never the credential) and writes the envelope. */
  public void reject(
      HttpServletRequest request, HttpServletResponse response, ErrorCode code, String message)
      throws IOException {
    AuditLog.event("auth_failure")
        .with("code", code.name())
        .with("method", request.getMethod())
        .with("path", request.getRequestURI())
        .with("remote_addr", request.getRemoteAddr())
        .warn();
    response.setStatus(code.status());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    json.writeValue(response.getOutputStream(), ErrorEnvelope.standard(code, message, null));
  }
}
