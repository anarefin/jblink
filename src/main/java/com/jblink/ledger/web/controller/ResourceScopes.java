package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.service.domain.Role;
import com.jblink.ledger.service.model.Caller;
import org.jspecify.annotations.Nullable;

/**
 * Role checks a controller needs beyond the central scope matrix (07 §5, ADR 0005): the matrix
 * checks the route's own resource against the caller's role scopes; an operation reserved to the
 * {@link Role#ADMIN admin} role whatever the route checks it here.
 */
final class ResourceScopes {

  private ResourceScopes() {}

  /**
   * Admin-only operations (jledger 15): only a caller holding {@link Role#ADMIN} passes. Fails
   * closed when no caller is bound.
   *
   * @throws ForbiddenException {@code AUTH_INSUFFICIENT_PERMISSIONS}
   */
  static void requireAdmin(@Nullable Caller caller) {
    if (caller == null || !caller.isAdmin()) {
      throw new ForbiddenException(
          ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
          "Insufficient permissions: only the admin role may do this");
    }
  }
}
