/**
 * Delayed work (04 §5; ADR 0001): the {@code ledger:q:delayed} ZSET scored by due time and the
 * leader-elected mover that hands due entries to their streams.
 */
@NullMarked
package com.jblink.ledger.queue.scheduler;

import org.jspecify.annotations.NullMarked;
