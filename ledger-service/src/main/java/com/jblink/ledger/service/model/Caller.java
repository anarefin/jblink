package com.jblink.ledger.service.model;

import com.jblink.ledger.service.domain.Role;
import java.security.Principal;
import java.util.List;
import java.util.Set;

/**
 * The authenticated caller of a request: a service identified by the SPIFFE ID in its mTLS client
 * certificate, holding the roles configuration maps that ID to (ADR 0005). The SPIFFE ID is the
 * actor recorded in the audit trail.
 *
 * @param spiffeId e.g. {@code spiffe://jblink.local/gateway}
 * @param roles never empty
 */
public record Caller(String spiffeId, Set<Role> roles) implements Principal {

  public Caller {
    if (spiffeId.isBlank()) {
      throw new IllegalArgumentException("spiffe id must not be blank");
    }
    roles = Set.copyOf(roles);
    if (roles.isEmpty()) {
      throw new IllegalArgumentException("a caller needs at least one role");
    }
  }

  /** Whether this caller holds {@code role}. */
  public boolean has(Role role) {
    return roles.contains(role);
  }

  /** Whether this caller may use {@code /admin/**}. */
  public boolean isAdmin() {
    return has(Role.ADMIN);
  }

  /** Every {@code resource:action} scope the roles grant. */
  public List<String> scopes() {
    return roles.stream().flatMap(r -> r.scopes().stream()).distinct().sorted().toList();
  }

  @Override
  public String getName() {
    return spiffeId;
  }

  @Override
  public String toString() {
    return spiffeId;
  }
}
