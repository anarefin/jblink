package com.jblink.ledger.security.service;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Caller;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The one central authorization table (07 §5), a port of Jblink {@code api/middleware/auth.go}
 * ({@code getResourceFromPath}, {@code isReadQueryPath}) and {@code scope.go} ({@code
 * methodToAction}). Every authenticated tenant request is decided here; there are no scattered
 * annotations.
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
   * accounts, identities and tokenization). Nothing serves them any more.
   */
  private static final Set<String> REMOVED_ROOTS =
      Set.of(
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
   * Decides {@code method path} for {@code caller}; the master key may do anything. {@code path} is
   * the decoded path within the application, as the dispatcher routes it. A path that is not in
   * canonical form (see {@link #isCanonical}) is refused to every caller: fail closed. A route
   * removed by jledger tickets 02 to 05 (see {@link #isRemovedRoute}) answers 404 {@code
   * GEN_NOT_FOUND} to every caller, whatever its scopes, as if it had never existed.
   */
  public static Decision decide(Caller caller, String method, String path) {
    if (!isCanonical(path)) {
      return Decision.deny(ErrorCode.AUTH_UNKNOWN_RESOURCE, "Unknown resource type");
    }
    if (isRemovedRoute(path)) {
      return REMOVED;
    }
    if (!(caller instanceof Caller.ApiKey key)) {
      return Decision.GRANTED;
    }
    Optional<String> resource = resourceFor(path);
    if (resource.isEmpty()) {
      return Decision.deny(ErrorCode.AUTH_UNKNOWN_RESOURCE, "Unknown resource type");
    }
    Optional<String> action = actionFor(method, path);
    boolean allowed =
        action.isPresent() && Scopes.permits(key.scopes(), resource.get(), action.get());
    if (!allowed && "POST".equals(method) && isReadQueryPath(path)) {
      allowed = Scopes.permits(key.scopes(), resource.get(), Scopes.WRITE);
    }
    if (allowed) {
      return Decision.GRANTED;
    }
    return Decision.deny(
        ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
        "Insufficient permissions for " + resource.get() + ":" + action.orElse(method));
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
   * Whether {@code path} (canonical) belongs to a feature removed in jledger tickets 02 to 05: any
   * path under a removed root, or a removed sub-resource of a balance or transaction.
   */
  public static boolean isRemovedRoute(String path) {
    String[] parts = stripLeadingSlash(path).split("/", -1);
    if (REMOVED_ROOTS.contains(parts[0])) {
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
