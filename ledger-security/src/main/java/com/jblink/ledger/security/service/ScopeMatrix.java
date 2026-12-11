package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Caller;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The one central authorization table (07 §5), a port of Jblink {@code api/middleware/auth.go}
 * ({@code getResourceFromPath}, {@code isReadQueryPath}) and {@code scope.go} ({@code
 * methodToAction}). Every authenticated request is decided here; there are no scattered
 * annotations. A caller's scopes are those its roles grant ({@link Caller#scopes()}); {@code
 * /admin/**} needs {@link com.jblink.ledger.service.domain.Role#ADMIN}.
 */
public final class ScopeMatrix {

  /** Path segments that are not resource names themselves (07 §5). */
  private static final Map<String, String> ALIASES =
      Map.of(
          "refund-transaction", "transactions",
          "balances-snapshots", "balances");

  private static final Map<String, String> METHOD_TO_ACTION =
      Map.of(
          "GET", Scopes.READ,
          "HEAD", Scopes.READ,
          "POST", Scopes.WRITE,
          "PUT", Scopes.WRITE,
          "PATCH", Scopes.WRITE,
          "DELETE", Scopes.DELETE);

  /** POST endpoints that only read: {@code :read} or {@code :write} both suffice (Jblink). */
  private static final Set<String> READ_QUERY_PATHS =
      Set.of("/ledgers/filter", "/balances/filter", "/transactions/filter");

  /**
   * First path segments of features removed in jledger tickets 02 to 05 (backup, hooks, search,
   * accounts, identities and tokenization) and by the single-tenant mTLS model of ADR 0005 (API
   * keys). Nothing serves them any more.
   */
  private static final Set<String> REMOVED_ROOTS =
      Set.of(
          "api-keys",
          "backup",
          "backup-s3",
          "hooks",
          "search",
          "multi-search",
          "accounts",
          "mocked-account",
          "identities");

  /**
   * Removed sub-resources: {@code /balances/{id}/lineage}, {@code /transactions/{id}/lineage} (02)
   * and {@code /balances/{id}/identity} (05).
   */
  private static final Map<String, Set<String>> REMOVED_SUB_RESOURCES =
      Map.of(
          "balances", Set.of("lineage", "identity"),
          "transactions", Set.of("lineage"));

  /** The admin sub-resources removed by ADR 0005: {@code /admin/tenants/**}. */
  private static final Set<String> REMOVED_ADMIN = Set.of("tenants");

  private static final String ADMIN = "admin";

  private static final Decision REMOVED =
      Decision.deny(ErrorCode.GEN_NOT_FOUND, "resource not found");

  private ScopeMatrix() {}

  /**
   * The outcome for one request.
   *
   * @param code why it was refused; {@code null} when granted
   */
  public record Decision(boolean granted, @Nullable ErrorCode code, String message) {

    static final Decision GRANTED = new Decision(true, null, "");

    static Decision deny(ErrorCode code, String message) {
      return new Decision(false, code, message);
    }
  }

  /**
   * Decides {@code method path} for {@code caller} by the scopes its roles grant. {@code path} is
   * the decoded path within the application, as the dispatcher routes it. A path that is not in
   * canonical form (see {@link #isCanonical}) is refused to every caller: fail closed. A removed
   * route (see {@link #isRemovedRoute}) answers 404 {@code GEN_NOT_FOUND} to every caller, whatever
   * its roles, as if it had never existed. {@code /admin} and {@code /admin/**} need the admin
   * role.
   */
  public static Decision decide(Caller caller, String method, String path) {
    return decide(caller.scopes(), caller.isAdmin(), method, path);
  }

  /** {@link #decide(Caller, String, String)} on bare scopes, for the scope table's own tests. */
  static Decision decide(Collection<String> scopes, boolean admin, String method, String path) {
    if (!isCanonical(path)) {
      return Decision.deny(ErrorCode.AUTH_UNKNOWN_RESOURCE, "Unknown resource type");
    }
    if (isRemovedRoute(path)) {
      return REMOVED;
    }
    if (isAdminPath(path)) {
      return admin
          ? Decision.GRANTED
          : Decision.deny(
              ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, "Insufficient permissions for admin");
    }
    Optional<String> resource = resourceFor(path);
    if (resource.isEmpty()) {
      return Decision.deny(ErrorCode.AUTH_UNKNOWN_RESOURCE, "Unknown resource type");
    }
    Optional<String> action = actionFor(method, path);
    boolean allowed = action.isPresent() && Scopes.permits(scopes, resource.get(), action.get());
    if (!allowed && "POST".equals(method) && isReadQueryPath(path)) {
      allowed = Scopes.permits(scopes, resource.get(), Scopes.WRITE);
    }
    if (allowed) {
      return Decision.GRANTED;
    }
    return Decision.deny(
        ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
        "Insufficient permissions for " + resource.get() + ":" + action.orElse(method));
  }

  /** Whether {@code path} (canonical) is {@code /admin} or under it. */
  public static boolean isAdminPath(String path) {
    return stripLeadingSlash(path).split("/", -1)[0].equals(ADMIN);
  }

  /** The resource of the first path segment, with the 07 §5 special cases. */
  public static Optional<String> resourceFor(String path) {
    List<String> parts = List.of(stripLeadingSlash(path).split("/", -1));
    String first = parts.getFirst();
    String alias = ALIASES.get(first);
    if (alias != null) {
      return Optional.of(alias);
    }
    if (parts.getLast().equals("metadata")) {
      return Optional.of("metadata");
    }
    return Scopes.RESOURCES.contains(first) ? Optional.of(first) : Optional.empty();
  }

  /** {@code read}, {@code write} or {@code delete}; read-only POST queries need only read. */
  public static Optional<String> actionFor(String method, String path) {
    if ("POST".equals(method) && isReadQueryPath(path)) {
      return Optional.of(Scopes.READ);
    }
    return Optional.ofNullable(METHOD_TO_ACTION.get(method));
  }

  /**
   * Whether {@code path} is a decoded, normalized path the table can judge unambiguously: it starts
   * with {@code /}, has no empty (except a trailing one), {@code .} or {@code ..} segment, and no
   * {@code ;}, {@code %}, backslash or control character.
   */
  public static boolean isCanonical(String path) {
    if (!path.startsWith("/")) {
      return false;
    }
    for (int i = 0; i < path.length(); i++) {
      char c = path.charAt(i);
      if (c == ';' || c == '%' || c == '\\' || Character.isISOControl(c)) {
        return false;
      }
    }
    String[] segments = path.substring(1).split("/", -1);
    for (int i = 0; i < segments.length; i++) {
      String segment = segments[i];
      boolean trailing = i == segments.length - 1;
      if ((segment.isEmpty() && !trailing) || segment.equals(".") || segment.equals("..")) {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether {@code path} (canonical) belongs to a removed feature: any path under a removed root
   * (jledger tickets 02 to 05, and {@code /api-keys}), under {@code /admin/tenants} (ADR 0005), or
   * a removed sub-resource of a balance or transaction.
   */
  public static boolean isRemovedRoute(String path) {
    String[] parts = stripLeadingSlash(path).split("/", -1);
    if (REMOVED_ROOTS.contains(parts[0])) {
      return true;
    }
    if (parts[0].equals(ADMIN) && parts.length > 1 && REMOVED_ADMIN.contains(parts[1])) {
      return true;
    }
    Set<String> removed = REMOVED_SUB_RESOURCES.get(parts[0]);
    return removed != null
        && (parts.length == 3 || (parts.length == 4 && parts[3].isEmpty()))
        && removed.contains(parts[2]);
  }

  private static boolean isReadQueryPath(String path) {
    return READ_QUERY_PATHS.contains(path);
  }

  private static String stripLeadingSlash(String path) {
    return path.startsWith("/") ? path.substring(1) : path;
  }
}
