package com.jblink.ledger.common.tenant;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.UnauthorizedException;
import java.util.Optional;

/**
 * The tenant the current request or task acts for (07 §2), held in a {@link ScopedValue}: bound
 * once per request by the security filter chain, and once per queue or outbox task. Every Spring
 * transaction copies it into {@code app.tenant_id}, which row-level security filters on.
 *
 * <p>A scoped value does not follow work handed to an executor: rebind it in each task.
 *
 * <p>It lives in {@code common} (not {@code security.context}) because persistence binds it into
 * each transaction and may not depend on the security layer.
 */
public final class TenantContext {

  private static final ScopedValue<String> TENANT = ScopedValue.newInstance();

  private TenantContext() {}

  /** The bound tenant, if any. */
  public static Optional<String> current() {
    return TENANT.isBound() ? Optional.of(TENANT.get()) : Optional.empty();
  }

  /**
   * The bound tenant.
   *
   * @throws UnauthorizedException {@code AUTH_MISSING_PRINCIPAL} when none is bound
   */
  public static String require() {
    return current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }

  /** Runs {@code op} with {@code tenantId} bound, for the duration of the call only. */
  public static <R, X extends Throwable> R callAs(
      String tenantId, ScopedValue.CallableOp<? extends R, X> op) throws X {
    if (tenantId.isBlank()) {
      throw new IllegalArgumentException("tenant id must not be blank");
    }
    return ScopedValue.where(TENANT, tenantId).call(op);
  }
}
