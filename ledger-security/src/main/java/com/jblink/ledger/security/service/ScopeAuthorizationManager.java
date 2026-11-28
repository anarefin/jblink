package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.model.Caller;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * Evaluates {@link ScopeMatrix} for every authenticated tenant request (07 §5). A caller without a
 * tenant credential is denied, which the entry point turns into 401 for anonymous requests.
 */
public final class ScopeAuthorizationManager
    implements AuthorizationManager<RequestAuthorizationContext> {

  /** A refusal that carries the 06 §3 code and message for the access-denied handler. */
  public static final class ScopeDenied extends AuthorizationDecision {

    private final ErrorCode code;
    private final String message;

    ScopeDenied(ErrorCode code, String message) {
      super(false);
      this.code = code;
      this.message = message;
    }

    public ErrorCode code() {
      return code;
    }

    public String message() {
      return message;
    }
  }

  @Override
  public AuthorizationResult authorize(
      Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
    Optional<Caller> caller =
        authentication.get() instanceof LedgerAuthentication l ? l.caller() : Optional.empty();
    if (caller.isEmpty()) {
      return new AuthorizationDecision(false);
    }
    HttpServletRequest request = context.getRequest();
    String path = request.getRequestURI().substring(request.getContextPath().length());
    ScopeMatrix.Decision d = ScopeMatrix.decide(caller.get(), request.getMethod(), path);
    ErrorCode code = d.code();
    if (d.granted() || code == null) {
      return new AuthorizationDecision(true);
    }
    return new ScopeDenied(code, d.message());
  }
}
