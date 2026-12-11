package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.actor.ActorContext;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import com.jblink.ledger.security.config.LedgerSecurityProperties;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.domain.Role;
import com.jblink.ledger.service.model.Caller;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates the caller by its mTLS client certificate (ADR 0005). The ledger never sees the TLS
 * handshake: the proxy in front of it (Istio's Envoy sidecar, or the Envoy container in docker
 * compose) verifies the certificate and forwards it in {@value ForwardedClientCert#HEADER} with
 * {@code SANITIZE_SET}, so the header a client sends itself never survives.
 *
 * <ol>
 *   <li>The header is believed only when the request's remote address is inside {@code
 *       ledger.security.trusted-proxy-cidrs}, i.e. it came from the proxy.
 *   <li>The {@code URI} of the header's last element must be a {@code spiffe://} URI.
 *   <li>That SPIFFE ID must be listed in {@code ledger.security.callers}.
 * </ol>
 *
 * A missing, untrusted or unparseable header is 401 {@code AUTH_MISSING_PRINCIPAL}; a SPIFFE ID
 * that is not configured is 403 {@code AUTH_INSUFFICIENT_PERMISSIONS}. Otherwise the {@link
 * LedgerAuthentication} of the {@link Caller} is set, and the rest of the chain runs with the
 * SPIFFE ID bound in {@link ActorContext}, so every transaction records it as {@code app.actor}.
 *
 * <p>Public paths ({@link #isPublicPath}) are not checked. With {@code
 * ledger.security.secure=false} (profile {@code local} only) a request without a usable identity
 * goes on anonymously instead of being refused.
 */
public final class ClientCertIdentityFilter extends OncePerRequestFilter {

  /** The springdoc OpenAPI document (05 API-10). */
  public static final String API_DOCS = "/v3/api-docs";

  static final String MISSING_PRINCIPAL = "no verified client certificate identity";
  static final String UNKNOWN_CALLER = "caller is not allowed";

  private final LedgerSecurityProperties properties;
  private final ErrorEnvelopeWriter errors;
  private final boolean required;

  /**
   * @param required whether a request without a usable identity is refused ({@code false} only when
   *     {@code ledger.security.secure=false} is honoured)
   */
  public ClientCertIdentityFilter(
      LedgerSecurityProperties properties, ErrorEnvelopeWriter errors, boolean required) {
    this.properties = properties;
    this.errors = errors;
    this.required = required;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return isPublicPath(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<String> spiffeId =
        properties.isTrustedProxy(request.getRemoteAddr())
            ? ForwardedClientCert.lastUri(header(request))
                .filter(LedgerSecurityProperties::isSpiffeId)
            : Optional.empty();
    if (spiffeId.isEmpty()) {
      if (required) {
        errors.reject(request, response, ErrorCode.AUTH_MISSING_PRINCIPAL, MISSING_PRINCIPAL);
      } else {
        chain.doFilter(request, response);
      }
      return;
    }
    Optional<Set<Role>> roles = properties.rolesOf(spiffeId.get());
    if (roles.isEmpty()) {
      if (required) {
        errors.reject(
            request,
            response,
            ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
            UNKNOWN_CALLER,
            spiffeId.get());
      } else {
        chain.doFilter(request, response);
      }
      return;
    }
    Caller caller = new Caller(spiffeId.get(), roles.get());
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(LedgerAuthentication.of(caller));
    SecurityContextHolder.setContext(context);
    try {
      ActorContext.callAs(
          caller.spiffeId(),
          () -> {
            chain.doFilter(request, response);
            return null;
          });
    } catch (IOException | ServletException | RuntimeException | Error e) {
      throw e;
    } catch (Throwable e) {
      throw new ServletException(e);
    }
  }

  /**
   * Every {@value ForwardedClientCert#HEADER} field joined by commas, as one header: a later field
   * is a later hop. {@code null} when there is none.
   */
  private static @Nullable String header(HttpServletRequest request) {
    Enumeration<String> values = request.getHeaders(ForwardedClientCert.HEADER);
    if (values == null) {
      return request.getHeader(ForwardedClientCert.HEADER);
    }
    List<String> all = Collections.list(values);
    return all.isEmpty() ? null : String.join(",", all);
  }

  /**
   * {@code GET /}, {@code /health}, {@code /actuator/health/**} (07 §4.1), and the OpenAPI document
   * {@code /v3/api-docs/**} (05 API-10; a 404 when springdoc is off, as under {@code prod}).
   */
  public static boolean isPublicPath(HttpServletRequest request) {
    if (!"GET".equals(request.getMethod())) {
      return false;
    }
    String path = request.getRequestURI().substring(request.getContextPath().length());
    return path.equals("/")
        || path.equals("/health")
        || path.startsWith("/actuator/health")
        || path.equals(API_DOCS)
        || path.startsWith(API_DOCS + "/");
  }
}
