package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.actor.ActorContext;
import org.jspecify.annotations.Nullable;

/**
 * Carries the request's {@link ActorContext} into work handed to another thread: a scoped value
 * does not follow it there, so the task binds it again.
 */
final class ActorScope {

  private ActorScope() {}

  /** The actor bound now, to hand to {@link #run}; {@code null} when none is. */
  static @Nullable String capture() {
    return ActorContext.current().orElse(null);
  }

  /** Runs {@code work} with {@code actor} bound, or unbound when it is {@code null}. */
  static void run(@Nullable String actor, Runnable work) {
    if (actor == null) {
      work.run();
      return;
    }
    ActorContext.callAs(
        actor,
        () -> {
          work.run();
          return null;
        });
  }
}
