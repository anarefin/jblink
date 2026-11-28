package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.security.config.JwtProperties;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.TenantStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Turns a validated bearer JWT into a {@link LedgerAuthentication} (07 §1, §4.2), so that JWT
 * callers meet exactly the checks API keys do:
 *
 * <ul>
 *   <li>the tenant comes from {@link JwtProperties#tenantClaim()}; an unknown tenant is 401 {@code
 *       AUTH_MISSING_PRINCIPAL} and a suspended one 403 {@code TENANT_SUSPENDED}, read on every
 *       request like the master key's;
 *   <li>role {@code tenant_admin} is the tenant master key ({@link Caller.MasterKey}: every scope,
 *       {@code owner} required on key management);
 *   <li>otherwise the token is an {@link Caller.ApiKey} owned by its subject, holding the {@code
 *       ledger:<resource>:<action>} values of {@code scope} / {@code scp} and the Jblink-style
 *       scopes of {@link JwtProperties#scopesClaim()}, judged by the same {@link ScopeMatrix};
 *   <li>role {@code platform_admin} adds the platform-admin authority (the {@code /admin} API).
 * </ul>
 *
 * A token without a tenant authenticates but can reach nothing tenant-scoped (07 §1).
 */
public final class JwtCallerConverter implements Converter<Jwt, AbstractAuthenticationToken> {

  public static final String TENANT_ADMIN = "tenant_admin";
  public static final String PLATFORM_ADMIN = "platform_admin";

  /** Prefix of {@code scope}/{@code scp} values meant for the ledger. */
  static final String SCOPE_PREFIX = "ledger:";

  /** The API-key id stand-in of a JWT caller; never collides with {@code api_key_<uuid>}. */
  static final String JWT_ID_PREFIX = "jwt:";

  private final TenantService tenants;
  private final JwtProperties properties;

  public JwtCallerConverter(TenantService tenants, JwtProperties properties) {
    this.tenants = tenants;
    this.properties = properties;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    String subject = jwt.getSubject() == null ? "" : jwt.getSubject();
    Set<String> roles = new LinkedHashSet<>(strings(claim(jwt, properties.rolesClaim())));
    boolean platformAdmin = roles.contains(PLATFORM_ADMIN);
    String tenantId =
        claim(jwt, properties.tenantClaim())
            .map(String::valueOf)
            .map(String::trim)
            .filter(t -> !t.isEmpty())
            .orElse(null);
    if (tenantId == null) {
      return LedgerAuthentication.jwt(subject, null, null, platformAdmin);
    }
    requireActiveTenant(tenantId, subject);
    Instant expiresAt = jwt.getExpiresAt();
    if (expiresAt == null) {
      // The decoder already requires exp; never let a token stand for an unbounded caller.
      throw new BearerRejectedException(
          ErrorCode.AUTH_INVALID_BEARER_TOKEN, "invalid bearer token", tenantId, subject);
    }
    Caller caller =
        roles.contains(TENANT_ADMIN)
            ? new Caller.MasterKey()
            : new Caller.ApiKey(
                JWT_ID_PREFIX + subject,
                subject,
                scopes(jwt),
                // Ticket 04's cap: keys this token creates may not outlive it.
                expiresAt);
    return LedgerAuthentication.jwt(subject, tenantId, caller, platformAdmin);
  }

  private void requireActiveTenant(String tenantId, String subject) {
    TenantStatus status;
    try {
      status = tenants.get(tenantId).status();
    } catch (NotFoundException e) {
      throw new BearerRejectedException(
          ErrorCode.AUTH_MISSING_PRINCIPAL,
          "no tenant could be resolved for this request",
          tenantId,
          subject);
    }
    if (status != TenantStatus.ACTIVE) {
      throw new BearerRejectedException(
          ErrorCode.TENANT_SUSPENDED, "tenant is suspended", tenantId, subject);
    }
  }

  /** {@code ledger:<resource>:<action>} from scope/scp, plus the configured Jblink-style claim. */
  List<String> scopes(Jwt jwt) {
    Set<String> out = new LinkedHashSet<>();
    for (String name : List.of("scope", "scp")) {
      for (String value : strings(claim(jwt, name))) {
        if (value.startsWith(SCOPE_PREFIX)) {
          String scope = value.substring(SCOPE_PREFIX.length());
          if (Scopes.isValid(scope)) {
            out.add(scope);
          }
        }
      }
    }
    String configured = properties.scopesClaim();
    if (configured != null && !configured.isBlank()) {
      for (String scope : strings(claim(jwt, configured))) {
        if (Scopes.isValid(scope)) {
          out.add(scope);
        }
      }
    }
    return List.copyOf(out);
  }

  /** The claim by literal name, else by dotted path through nested objects. */
  static Optional<Object> claim(Jwt jwt, String name) {
    Map<String, Object> claims = jwt.getClaims();
    Object literal = claims.get(name);
    if (literal != null) {
      return Optional.of(literal);
    }
    Object current = claims;
    for (String part : name.split("\\.", -1)) {
      if (!(current instanceof Map<?, ?> map)) {
        return Optional.empty();
      }
      current = map.get(part);
      if (current == null) {
        return Optional.empty();
      }
    }
    return Optional.of(current);
  }

  /** A list claim, or a space-separated string claim, as strings. */
  private static List<String> strings(Optional<Object> value) {
    @Nullable Object v = value.orElse(null);
    List<String> out = new ArrayList<>();
    if (v instanceof Collection<?> c) {
      c.forEach(e -> out.add(String.valueOf(e).trim()));
    } else if (v instanceof String s) {
      for (String part : s.trim().split("\\s+", -1)) {
        out.add(part);
      }
    }
    out.removeIf(String::isEmpty);
    return out;
  }
}
