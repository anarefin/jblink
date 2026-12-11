package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.model.Caller;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.util.UriUtils;

/**
 * Evaluates {@link ScopeMatrix} for every authenticated request (07 §5, ADR 0005), {@code
 * /admin/**} included. An anonymous request is denied, which the entry point turns into 401.
 *
 * <p>The table is evaluated on the percent-decoded path within the application, the path Spring MVC
 * dispatches on, never on the raw URI: {@code /ledgers/f%69lter} is judged as {@code
 * /ledgers/filter}. A path that cannot be decoded unambiguously (malformed escapes, an encoded
 * {@code /}, backslash or {@code %}, or a context-path mismatch) is refused, as is any decoded path
 * {@link ScopeMatrix} does not accept as canonical.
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

  private static final ScopeDenied UNRESOLVABLE =
      new ScopeDenied(ErrorCode.AUTH_UNKNOWN_RESOURCE, "Unknown resource type");

  /** Escapes whose decoding would change the segment structure the dispatcher sees. */
  private static final String[] AMBIGUOUS_ESCAPES = {"%2f", "%5c", "%25"};

  @Override
  public AuthorizationResult authorize(
      Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
    if (!(authentication.get() instanceof LedgerAuthentication l)) {
      return new AuthorizationDecision(false);
    }
    Caller caller = l.caller();
    Optional<String> path = decodedPath(context.getRequest());
    if (path.isEmpty()) {
      return UNRESOLVABLE;
    }
    ScopeMatrix.Decision d =
        ScopeMatrix.decide(caller, context.getRequest().getMethod(), path.get());
    ErrorCode code = d.code();
    if (d.granted() || code == null) {
      return new AuthorizationDecision(true);
    }
    return new ScopeDenied(code, d.message());
  }

  /** The decoded path within the application, or empty when it cannot be derived unambiguously. */
  static Optional<String> decodedPath(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String contextPath = request.getContextPath();
    if (uri == null || contextPath == null || !uri.startsWith(contextPath)) {
      return Optional.empty();
    }
    String raw = uri.substring(contextPath.length());
    String lower = raw.toLowerCase(Locale.ROOT);
    for (String escape : AMBIGUOUS_ESCAPES) {
      if (lower.contains(escape)) {
        return Optional.empty();
      }
    }
    try {
      return Optional.of(UriUtils.decode(raw, StandardCharsets.UTF_8));
    } catch (IllegalArgumentException malformed) {
      return Optional.empty();
    }
  }
}
