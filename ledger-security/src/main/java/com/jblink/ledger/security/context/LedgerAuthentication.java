package com.jblink.ledger.security.context;

import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * An authenticated caller: either the platform admin (no tenant, 07 §1) or a tenant credential.
 * Never holds the credential itself.
 */
public final class LedgerAuthentication extends AbstractAuthenticationToken {

  public static final String ROLE_PLATFORM_ADMIN = "ROLE_PLATFORM_ADMIN";
  public static final String ROLE_TENANT = "ROLE_TENANT";

  /** The master key grants every scope in its tenant (07 §4.3). */
  public static final String ALL_SCOPES = "*:*";

  private final String principal;
  private final @Nullable String tenantId;

  private LedgerAuthentication(
      String principal, @Nullable String tenantId, List<GrantedAuthority> authorities) {
    super(authorities);
    this.principal = principal;
    this.tenantId = tenantId;
    setAuthenticated(true);
  }

  public static LedgerAuthentication platformAdmin() {
    return new LedgerAuthentication(
        "platform_admin", null, List.of(new SimpleGrantedAuthority(ROLE_PLATFORM_ADMIN)));
  }

  public static LedgerAuthentication masterKey(String tenantId) {
    return new LedgerAuthentication(
        "master_key",
        tenantId,
        List.of(new SimpleGrantedAuthority(ROLE_TENANT), new SimpleGrantedAuthority(ALL_SCOPES)));
  }

  /** The tenant this caller acts for; empty for the platform admin. */
  public Optional<String> tenantId() {
    return Optional.ofNullable(tenantId);
  }

  @Override
  public @Nullable Object getCredentials() {
    return null;
  }

  @Override
  public Object getPrincipal() {
    return principal;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    return other instanceof LedgerAuthentication o
        && principal.equals(o.principal)
        && java.util.Objects.equals(tenantId, o.tenantId);
  }

  @Override
  public int hashCode() {
    return java.util.Objects.hash(principal, tenantId);
  }
}
