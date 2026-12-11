package com.jblink.ledger.common.tenant;

import java.util.Optional;

/**
 * Who the current request acts as (jledger ticket 06): the API key id, the JWT subject or {@code
 * master_key}. Bound beside {@link TenantContext} by the security filter chain; every Spring
 * transaction copies it into {@code app.actor}, which the {@code metadata_history} trigger records
 * as {@code changed_by}. Unbound (queue workers, schedulers) the database role is recorded instead.
 */
public final class ActorContext {

  private static final ScopedValue<String> ACTOR = ScopedValue.newInstance();

  private ActorContext() {}

  /** The bound actor, if any. */
  public static Optional<String> current() {
    return ACTOR.isBound() ? Optional.of(ACTOR.get()) : Optional.empty();
  }

  /** Runs {@code op} with {@code actor} bound, for the duration of the call only. */
  public static <R, X extends Throwable> R callAs(
      String actor, ScopedValue.CallableOp<? extends R, X> op) throws X {
    return ScopedValue.where(ACTOR, actor).call(op);
  }
}
