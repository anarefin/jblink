package com.jblink.ledger.service.domain;

import java.util.Collection;
import java.util.Set;

/**
 * Caller scopes {@code resource:action} (07 §5), granted by a caller's {@link Role}s; a port of
 * Jblink {@code api/middleware/scope.go}: {@code HasPermission} and {@code ScopeCovers}. {@code *}
 * is a wildcard for either part.
 */
public final class Scopes {

  public static final String WILDCARD = "*";

  public static final String READ = "read";
  public static final String WRITE = "write";
  public static final String DELETE = "delete";

  /** The 07 §5 resources, without the wildcard. */
  public static final Set<String> RESOURCES =
      Set.of(
          "ledgers",
          "balances",
          "transactions",
          "balance-monitors",
          "reconciliation",
          "metadata",
          "events");

  public static final Set<String> ACTIONS = Set.of(READ, WRITE, DELETE);

  private Scopes() {}

  /**
   * {@code HasPermission}: whether any of {@code scopes} allows {@code action} on {@code resource}.
   */
  public static boolean permits(Collection<String> scopes, String resource, String action) {
    String requested = resource + ":" + action;
    return scopes.stream().anyMatch(s -> covers(s, requested));
  }

  /** {@code ScopeCovers}: whether {@code granted} is at least as broad as {@code requested}. */
  public static boolean covers(String granted, String requested) {
    String[] g = parse(granted);
    String[] r = parse(requested);
    if (g == null || r == null) {
      return false;
    }
    boolean resource = g[0].equals(WILDCARD) || g[0].equals(r[0]);
    boolean action = g[1].equals(WILDCARD) || g[1].equals(r[1]);
    return resource && action;
  }

  /** A known resource (or {@code *}) and a known action (or {@code *}). */
  public static boolean isValid(String scope) {
    String[] p = parse(scope);
    return p != null
        && (p[0].equals(WILDCARD) || RESOURCES.contains(p[0]))
        && (p[1].equals(WILDCARD) || ACTIONS.contains(p[1]));
  }

  private static String @org.jspecify.annotations.Nullable [] parse(String scope) {
    String[] parts = scope.split(":", -1);
    if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
      return null;
    }
    return parts;
  }
}
