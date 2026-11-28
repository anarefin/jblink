/**
 * Hooks over Redis (08 §2; ticket 27): the active-hook cache, the hook call queue {@code
 * ledger:q:hook}, the {@code HOOK} outbox dispatcher and the hook workers.
 */
@NullMarked
package com.jblink.ledger.queue.hook;

import org.jspecify.annotations.NullMarked;
