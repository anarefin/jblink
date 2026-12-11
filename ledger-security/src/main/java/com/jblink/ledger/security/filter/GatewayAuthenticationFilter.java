package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.TenantStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Jledger 19 (D-119.1): {@code ledger.security.auth-mode=gateway}. Authentication happens in the
 * gateway in front of the ledger, so the ledger verifies no credential (no bcrypt, no API-key
 * lookup) and trusts what the gateway forwards:
 *
 * <ul>
 *   <li>{@value #TENANT_HEADER}: the tenant the caller acts for. An unknown tenant is 401 {@code
 *       AUTH_MISSING_PRINCIPAL}, a suspended one 403 {@code TENANT_SUSPENDED}.
 *   <li>{@value #SUBJECT_HEADER}: the caller's id for logs, audit and {@code JBLINK_GENERATED_BY};
 *       {@code gateway} when absent.
 *   <li>{@value #ROLES_HEADER}: {@code tenant_admin} (the tenant's master-key equivalent, every
 *       scope) and/or {@code platform_admin} (the {@code /admin} API), space or comma separated.
 *   <li>{@value #SCOPES_HEADER}: without {@code tenant_admin}, the caller is an API-key equivalent
 *       holding these Jblink scopes ({@code transactions:write} ...), judged by the same scope
 *       table as an API key. Invalid scopes are dropped.
 *   <li>{@value #SECRET_HEADER}: when {@code ledger.security.gateway.shared-secret} is set, every
 *       non-public request must carry it (compared in constant time), else 401.
 * </ul>
 *
 * The mapping is the one bearer JWTs get ({@code JwtCallerConverter}). With no {@value
 * #TENANT_HEADER} and no {@code platform_admin} role the request goes on unauthenticated and is
 * refused where a caller is required. {@code X-Jblink-Key} is neither checked nor honoured. {@code
 * X-Platform-Key} still authenticates the platform admin (a cheap digest comparison).
 *
 * <p>The ledger must then be reachable only through the gateway (network policy): anyone who can
 * reach it directly can claim any tenant, unless the shared secret is set.
 */
public final class GatewayAuthenticationFilter extends OncePerRequestFilter {

  public static final String TENANT_HEADER = "X-Jblink-Tenant";
  public static final String SUBJECT_HEADER = "X-Jblink-Subject";
  public static final String ROLES_HEADER = "X-Jblink-Roles";
  public static final String SCOPES_HEADER = "X-Jblink-Scopes";
  public static final String SECRET_HEADER = "X-Jblink-Gateway-Secret";

  /**
   * Request attribute set when the gateway shared secret is missing or wrong: such a request did
   * not come through the gateway, so only it is charged to the brute-force guard's per-address
   * bucket (charging other refusals would let a caller behind the gateway lock the gateway out).
   */
  public static final String SECRET_REFUSED_ATTRIBUTE =
      GatewayAuthenticationFilter.class.getName() + ".secretRefused";

  static final String TENANT_ADMIN = "tenant_admin";
  static final String PLATFORM_ADMIN = "platform_admin";
  static final String DEFAULT_SUBJECT = "gateway";

  /** The API-key id stand-in of a gateway caller; never collides with {@code api_key_<uuid>}. */
  static final String GATEWAY_ID_PREFIX = "gateway:";

  /** Keys a gateway caller creates may not outlive this (the JWT {@code exp} cap's stand-in). */
  static final Duration CALLER_LIFETIME = Duration.ofHours(24);

  private static final Pattern SEPARATORS = Pattern.compile("[\\s,]+");

  private final TenantService tenants;
  private final ErrorEnvelopeWriter errors;
  private final byte @Nullable [] secretDigest;
  private final byte @Nullable [] platformKeyDigest;

  public GatewayAuthenticationFilter(
      TenantService tenants,
      ErrorEnvelopeWriter errors,
      @Nullable String sharedSecret,
      @Nullable String platformAdminKey) {
    this.tenants = tenants;
    this.errors = errors;
    this.secretDigest = digestOrNull(sharedSecret);
    this.platformKeyDigest = digestOrNull(platformAdminKey);
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return CredentialAuthenticationFilter.isPublicPath(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (secretDigest != null) {
      String presented = header(request, SECRET_HEADER);
      if (presented == null || !MessageDigest.isEqual(secretDigest, sha256(presented))) {
        request.setAttribute(SECRET_REFUSED_ATTRIBUTE, true);
        errors.reject(request, response, ErrorCode.AUTH_INVALID_API_KEY, "invalid gateway secret");
        return;
      }
    }
    String platformKey = header(request, CredentialAuthenticationFilter.PLATFORM_KEY_HEADER);
    if (platformKey != null) {
      if (platformKeyDigest == null
          || !MessageDigest.isEqual(platformKeyDigest, sha256(platformKey))) {
        errors.reject(
            request,
            response,
            ErrorCode.AUTH_INVALID_API_KEY,
            CredentialAuthenticationFilter.INVALID_KEY);
        return;
      }
      authenticate(LedgerAuthentication.platformAdmin());
      chain.doFilter(request, response);
      return;
    }
    String tenantId = header(request, TENANT_HEADER);
    String subject = header(request, SUBJECT_HEADER);
    String name = subject == null ? DEFAULT_SUBJECT : subject;
    Set<String> roles = values(header(request, ROLES_HEADER));
    boolean platformAdmin = roles.contains(PLATFORM_ADMIN);
    if (tenantId != null) {
      ErrorCode refusal = refusal(tenantId);
      if (refusal == ErrorCode.AUTH_MISSING_PRINCIPAL) {
        errors.reject(request, response, refusal, TenantBindingFilter.MISSING_PRINCIPAL);
        return;
      }
      if (refusal != null) {
        errors.reject(request, response, refusal, "tenant is suspended");
        return;
      }
      Caller caller =
          roles.contains(TENANT_ADMIN)
              ? new Caller.MasterKey()
              : new Caller.ApiKey(
                  GATEWAY_ID_PREFIX + name,
                  name,
                  scopes(header(request, SCOPES_HEADER)),
                  Instant.now().plus(CALLER_LIFETIME));
      authenticate(LedgerAuthentication.jwt(name, tenantId, caller, platformAdmin));
    } else if (platformAdmin) {
      authenticate(LedgerAuthentication.jwt(name, null, null, true));
    }
    chain.doFilter(request, response);
  }

  /** {@code null} when the tenant exists and is active, else the error to answer. */
  private @Nullable ErrorCode refusal(String tenantId) {
    try {
      return tenants.get(tenantId).status() == TenantStatus.ACTIVE
          ? null
          : ErrorCode.TENANT_SUSPENDED;
    } catch (NotFoundException e) {
      return ErrorCode.AUTH_MISSING_PRINCIPAL;
    }
  }

  private static List<String> scopes(@Nullable String header) {
    return values(header).stream().filter(Scopes::isValid).toList();
  }

  private static Set<String> values(@Nullable String header) {
    Set<String> out = new LinkedHashSet<>();
    if (header != null) {
      for (String part : SEPARATORS.split(header.trim(), -1)) {
        if (!part.isEmpty()) {
          out.add(part);
        }
      }
    }
    return out;
  }

  private static void authenticate(LedgerAuthentication authentication) {
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
  }

  private static @Nullable String header(HttpServletRequest request, String name) {
    String value = request.getHeader(name);
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static byte @Nullable [] digestOrNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : sha256(value);
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
