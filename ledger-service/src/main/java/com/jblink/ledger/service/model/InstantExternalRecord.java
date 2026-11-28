package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One external transaction sent inline to {@code POST /reconciliation/start-instant} (05 §11),
 * Jblink {@code model.ExternalTransaction}.
 *
 * @param id the caller's id; {@code null} gets {@code ext_<uuidv7>}
 * @param amount major units, exactly as sent
 */
public record InstantExternalRecord(
    @Nullable String id,
    BigDecimal amount,
    String currency,
    String reference,
    String description,
    Instant date,
    String source) {}
