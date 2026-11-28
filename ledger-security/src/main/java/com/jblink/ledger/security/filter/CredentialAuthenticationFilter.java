package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.security.service.ApiKeyAuthenticator;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.MasterKey;
import com.jblink.ledger.service.model.VerifiedApiKey;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code X-Platform-Key} (the bootstrap platform-admin key, 07 §1) and {@code
 * X-Jblink-Key} master keys {@code mk_<tenant_id>_<secret>} (A-14, 07 §4.3). A request with neither
 * header passes on unauthenticated and the entry point answers 401 {@code AUTH_MISSING_API_KEY}
 * where credentials are required. A bad credential is refused here, in the 06 §1 envelope. Any
 * other {@code X-Jblink-Key} value is an API key (07 §4.3), which binds the key's tenant.
 */
public final class CredentialAuthenticationFilter extends OncePerRequestFilter {

  public static final String API_KEY_HEADER = "X-Jblink-Key";
  public static final String PLATFORM_KEY_HEADER = "X-Platform-Key";

  static final String INVALID_KEY = "invalid API key";

  private final TenantService tenants;
  private final ApiKeyAuthenticator apiKeys;
  private final ErrorEnvelopeWriter errors;
  private final byte @Nullable [] platformKeyDigest;

  public CredentialAuthenticationFilter(
      TenantService tenants,
      ApiKeyAuthenticator apiKeys,
      ErrorEnvelopeWriter errors,
      @Nullable String platformAdminKey) {
    this.tenants = tenants;
    this.apiKeys = apiKeys;
    this.errors = errors;
    this.platformKeyDigest =
        platformAdminKey == null || platformAdminKey.isBlank() ? null : sha256(platformAdminKey);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String platformKey = header(request, PLATFORM_KEY_HEADER);
    String apiKey = header(request, API_KEY_HEADER);
    if (platformKey != null) {
      if (!isPlatformKey(platformKey)) {
        errors.reject(request, response, ErrorCode.AUTH_INVALID_API_KEY, INVALID_KEY);
        return;
      }
      authenticate(LedgerAuthentication.platformAdmin());
    } else if (apiKey != null) {
      try {
        authenticate(tenantCredential(apiKey));
      } catch (LedgerException e) {
        errors.reject(request, response, e.code(), e.getMessage());
        return;
      }
    }
    chain.doFilter(request, response);
  }

  /** A master key {@code mk_<tenant>_<secret>} (A-14), else an API key (07 §4.3). */
  private LedgerAuthentication tenantCredential(String key) {
    if (MasterKey.parse(key).isPresent()) {
      return LedgerAuthentication.masterKey(tenants.authenticateMasterKey(key));
    }
    VerifiedApiKey verified = apiKeys.authenticate(key);
    return LedgerAuthentication.apiKey(verified.tenantId(), verified.caller());
  }

  /** The springdoc OpenAPI document (05 API-10). */
  public static final String API_DOCS = "/v3/api-docs";

  /** Public paths (07 §4.1) ignore credentials, so a stale key never breaks a health probe. */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return isPublicPath(request);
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

  /** Constant time, and independent of the configured key's length. */
  private boolean isPlatformKey(String presented) {
    return platformKeyDigest != null && MessageDigest.isEqual(platformKeyDigest, sha256(presented));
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

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
