package com.jblink.ledger.service.domain;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * What a caller is allowed to do. A caller's mTLS identity (its SPIFFE ID) is mapped to one or more
 * roles in configuration ({@code ledger.security.callers}); each role grants a fixed set of {@link
 * Scopes} ({@code resource:action}). See ADR 0005.
 */
public enum Role {
  /** Posts money: create, commit and void transactions (inflight and bulk included). */
  POSTER(
      "poster",
      List.of(
          "transactions:read",
          "transactions:write",
          "balances:read",
          "balances:write",
          "ledgers:read",
          "metadata:read",
          "metadata:write")),
  /** Reads everything: every GET and every read-only query. */
  READER("reader", List.of("*:read")),
  /** Reconciliation and matching rules, plus the reads they need. */
  OPS_RECON(
      "ops_recon",
      List.of(
          "reconciliation:*",
          "transactions:read",
          "balances:read",
          "ledgers:read",
          "metadata:read")),
  /** Everything, including {@code /admin/**}. */
  ADMIN("admin", List.of("*:*"));

  private final String wireName;

  @SuppressWarnings("ImmutableEnumChecker") // always a List.of(...), which is unmodifiable
  private final List<String> scopes;

  Role(String wireName, List<String> scopes) {
    this.wireName = wireName;
    this.scopes = scopes;
  }

  /** The name used in configuration, e.g. {@code ops_recon}. */
  public String wireName() {
    return wireName;
  }

  /** The {@code resource:action} scopes this role grants. */
  public List<String> scopes() {
    return scopes;
  }

  /** The role with this configuration name, case-insensitive. */
  public static Optional<Role> fromWireName(String name) {
    return Arrays.stream(values())
        .filter(r -> r.wireName.equalsIgnoreCase(name.trim()))
        .findFirst();
  }
}
