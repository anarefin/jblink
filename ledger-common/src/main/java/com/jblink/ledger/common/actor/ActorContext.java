package com.jblink.ledger.common.actor;

import java.util.Optional;

/**
 * Who the current request acts as (jledger ticket 06): the authenticated principal named by the
 * gateway or the JWT subject. Bound by the security filter chain; every Spring transaction copies
 * it into {@code app.actor}, which the {@code metadata_history} trigger records as {@code
 * changed_by}. Unbound (queue workers, schedulers) the database role is recorded instead.
 *
 * <p>A scoped value does not follow work handed to an executor: rebind it in each task.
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
