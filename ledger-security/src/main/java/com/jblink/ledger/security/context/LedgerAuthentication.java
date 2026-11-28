package com.jblink.ledger.security.context;

import com.jblink.ledger.service.model.Caller;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * An authenticated caller: the platform admin (no tenant, 07 §1), a tenant credential whose
 * principal is its {@link Caller} (the master key, or an API key with its scopes as authorities),
 * or a bearer JWT mapped onto one of those (07 §4.2). Never holds the credential itself.
 *
 * <p>{@link #getName()} is the log and audit label: {@code master_key}, the API key id, or the JWT
 * subject. {@link #generatedBy()} is what {@code JBLINK_GENERATED_BY} records (API-11).
 */
public final class LedgerAuthentication extends AbstractAuthenticationToken {

  public static final String ROLE_PLATFORM_ADMIN = "ROLE_PLATFORM_ADMIN";
  public static final String ROLE_TENANT = "ROLE_TENANT";

  /** The master key grants every scope in its tenant (07 §4.3). */
  public static final String ALL_SCOPES = "*:*";

  private final @Nullable Caller caller;
  private final @Nullable String tenantId;
  private final String label;
  private final @Nullable String generatedBy;

  private LedgerAuthentication(
      @Nullable Caller caller,
      @Nullable String tenantId,
      String label,
      @Nullable String generatedBy,
      List<GrantedAuthority> authorities) {
    super(authorities);
    this.caller = caller;
    this.tenantId = tenantId;
    this.label = label;
    this.generatedBy = generatedBy;
    setAuthenticated(true);
  }

  public static LedgerAuthentication platformAdmin() {
    return new LedgerAuthentication(
        null,
        null,
        "platform_admin",
        null,
        List.of(new SimpleGrantedAuthority(ROLE_PLATFORM_ADMIN)));
  }

  public static LedgerAuthentication masterKey(String tenantId) {
    Caller.MasterKey key = new Caller.MasterKey();
    return new LedgerAuthentication(key, tenantId, key.getName(), null, tenantAuthorities(key));
  }

  /** An API key of {@code tenantId}; its scopes become authorities (07 §5). */
  public static LedgerAuthentication apiKey(String tenantId, Caller.ApiKey key) {
    return new LedgerAuthentication(
        key, tenantId, key.apiKeyId(), key.apiKeyId(), tenantAuthorities(key));
  }

  /**
   * A bearer JWT of {@code subject} (07 §4.2).
   *
   * @param tenantId the tenant claim; {@code null} when the token names none
   * @param caller the tenant credential it is equivalent to ({@code tenant_admin}: the master key;
   *     otherwise an API key with the token's scopes); {@code null} without a tenant
   * @param platformAdmin whether it carries role {@code platform_admin}
   */
  public static LedgerAuthentication jwt(
      String subject, @Nullable String tenantId, @Nullable Caller caller, boolean platformAdmin) {
    List<GrantedAuthority> authorities =
        caller == null || tenantId == null ? new ArrayList<>() : tenantAuthorities(caller);
    if (platformAdmin) {
      authorities.add(new SimpleGrantedAuthority(ROLE_PLATFORM_ADMIN));
    }
    return new LedgerAuthentication(
        tenantId == null ? null : caller, tenantId, subject, subject, authorities);
  }

  private static List<GrantedAuthority> tenantAuthorities(Caller caller) {
    List<GrantedAuthority> authorities = new ArrayList<>();
    authorities.add(new SimpleGrantedAuthority(ROLE_TENANT));
    switch (caller) {
      case Caller.MasterKey m -> authorities.add(new SimpleGrantedAuthority(ALL_SCOPES));
      case Caller.ApiKey k ->
          k.scopes().forEach(s -> authorities.add(new SimpleGrantedAuthority(s)));
    }
    return authorities;
  }

  /** The tenant this caller acts for; empty for the platform admin. */
  public Optional<String> tenantId() {
    return Optional.ofNullable(tenantId);
  }

  /** The tenant credential; empty for the platform admin. */
  public Optional<Caller> caller() {
    return Optional.ofNullable(caller);
  }

  /**
   * The {@code JBLINK_GENERATED_BY} stamp: the API key id or JWT subject; empty for master keys.
   */
  public Optional<String> generatedBy() {
    return Optional.ofNullable(generatedBy);
  }

  @Override
  public String getName() {
    return label;
  }

  @Override
  public @Nullable Object getCredentials() {
    return null;
  }

  @Override
  public Object getPrincipal() {
    return caller != null ? caller : label;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    return other instanceof LedgerAuthentication o
        && Objects.equals(caller, o.caller)
        && Objects.equals(tenantId, o.tenantId)
        && label.equals(o.label)
        && List.copyOf(getAuthorities()).equals(List.copyOf(o.getAuthorities()));
  }

  @Override
  public int hashCode() {
    return Objects.hash(caller, tenantId, label);
  }
}
