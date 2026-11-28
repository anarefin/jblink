package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Caller;
import org.jspecify.annotations.Nullable;

/**
 * The cross-resource scope checks (07 §5, security over parity): the scope matrix checks the
 * route's own resource, and a controller whose request touches another resource (creates it, reads
 * it, links it) checks that resource's scope here. Only API keys are limited; the master key and
 * JWT callers pass, as everywhere.
 */
final class ResourceScopes {

  private ResourceScopes() {}

  /**
   * An API key needs {@code resource:action}; for a read, {@code resource:write} also passes.
   *
   * @throws ForbiddenException {@code AUTH_INSUFFICIENT_PERMISSIONS}
   */
  static void require(@Nullable Caller caller, String resource, String action) {
    if (!(caller instanceof Caller.ApiKey key)) {
      return;
    }
    boolean granted =
        Scopes.permits(key.scopes(), resource, action)
            || (Scopes.READ.equals(action) && Scopes.permits(key.scopes(), resource, Scopes.WRITE));
    if (!granted) {
      throw new ForbiddenException(
          ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
          "Insufficient permissions for " + resource + ":" + action);
    }
  }

  /** {@link #require} with {@code resource:read}, when {@code id} names an existing resource. */
  static void requireReadIfLinked(@Nullable Caller caller, String resource, @Nullable String id) {
    if (id != null && !id.isBlank()) {
      require(caller, resource, Scopes.READ);
    }
  }
}
