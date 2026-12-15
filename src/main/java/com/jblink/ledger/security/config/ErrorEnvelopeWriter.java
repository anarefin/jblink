package com.jblink.ledger.security.config;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.security.service.ScopeAuthorizationManager;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes security failures in the Jblink error envelope (06 §1, §2) and records each one in the
 * audit log (07 §11), for the entry points, the access-denied handler and the authentication
 * filters.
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
        reject(request, response, ErrorCode.AUTH_MISSING_PRINCIPAL, AUTHENTICATION_REQUIRED);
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

  /**
   * Audits the failure, with the caller's SPIFFE ID when one is authenticated, and writes the
   * envelope.
   */
  public void reject(
      HttpServletRequest request, HttpServletResponse response, ErrorCode code, String message)
      throws IOException {
    String caller = null;
    if (SecurityContextHolder.getContext().getAuthentication() instanceof LedgerAuthentication a) {
      caller = a.getName();
    }
    reject(request, response, code, message, caller);
  }

  /**
   * As {@link #reject(HttpServletRequest, HttpServletResponse, ErrorCode, String)}, naming the
   * caller explicitly (a SPIFFE ID that is not authenticated, for instance).
   */
  public void reject(
      HttpServletRequest request,
      HttpServletResponse response,
      ErrorCode code,
      String message,
      @Nullable String caller)
      throws IOException {
    AuditLog.event("auth_failure")
        .with("code", code.name())
        .with("caller", caller)
        .with("method", request.getMethod())
        .with("path", request.getRequestURI())
        .with("remote_addr", request.getRemoteAddr())
        .warn();
    response.setStatus(code.status());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    json.writeValue(response.getOutputStream(), ErrorEnvelope.standard(code, message, null));
  }
}
