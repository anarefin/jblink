package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;

/**
 * A validated commit or void of {@code transactionId} (05 §5 {@code PUT /transactions/inflight}).
 *
 * @param transactionId an INFLIGHT row, or the parent of inflight legs (a queued hold, a split)
 * @param amount a commit amount in major units, converted with the hold's precision; bounded and
 *     positive (the web layer checks it first)
 * @param preciseAmount a commit amount in minor units; wins over {@code amount}, as in Jblink.
 *     Neither means the full remainder. Ignored for a void
 * @param reference the caller's reference for the child row, also the action's idempotency key
 *     (IF-8)
 * @param skipQueue run the action now (IF-9) instead of queueing it (IF-7)
 */
public record InflightActionRequest(
    String transactionId,
    InflightAction action,
    @Nullable BigDecimal amount,
    @Nullable BigInteger preciseAmount,
    @Nullable String reference,
    boolean skipQueue) {}
