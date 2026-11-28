package com.jblink.ledger.archfixture.queue.model;

/** Violates: a queued task carries a floating-point amount. */
public record FloatTask(Float amount) {}
