package com.jblink.ledger.security.context;

import com.jblink.ledger.service.domain.Role;
import com.jblink.ledger.service.model.Caller;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * An authenticated caller (ADR 0005): the service whose mTLS client certificate carried a
 * configured SPIFFE ID. Its principal is the {@link Caller}; its authorities are one {@code
 * ROLE_<ROLE>} per role (e.g. {@link #ROLE_ADMIN}) and every {@code resource:action} scope those
 * roles grant. {@link #getName()} is the SPIFFE ID, the label for logs, audit, rate limits and
 * {@code JBLINK_GENERATED_BY}.
 */
public final class LedgerAuthentication extends AbstractAuthenticationToken {

  /** The authority of {@link Role#ADMIN}, required by {@code /admin/**}. */
  public static final String ROLE_ADMIN = authority(Role.ADMIN);

  private final Caller caller;

  private LedgerAuthentication(Caller caller, List<GrantedAuthority> authorities) {
    super(authorities);
    this.caller = caller;
    setAuthenticated(true);
  }

  /** {@code caller}, with its roles and scopes as authorities. */
  public static LedgerAuthentication of(Caller caller) {
    List<GrantedAuthority> authorities = new ArrayList<>();
    caller.roles().stream()
        .sorted()
        .forEach(r -> authorities.add(new SimpleGrantedAuthority(authority(r))));
    caller.scopes().forEach(s -> authorities.add(new SimpleGrantedAuthority(s)));
    return new LedgerAuthentication(caller, authorities);
  }

  /** {@code ROLE_} and the role's enum name, e.g. {@code ROLE_OPS_RECON}. */
  public static String authority(Role role) {
    return "ROLE_" + role.name();
  }

  public Caller caller() {
    return caller;
  }

  /** The caller's SPIFFE ID. */
  public String spiffeId() {
    return caller.spiffeId();
  }

  @Override
  public String getName() {
    return caller.spiffeId();
  }

  @Override
  public @Nullable Object getCredentials() {
    return null;
  }

  @Override
  public Caller getPrincipal() {
    return caller;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    return other instanceof LedgerAuthentication o && caller.equals(o.caller);
  }

  @Override
  public int hashCode() {
    return caller.hashCode();
  }
}
