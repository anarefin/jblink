package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One row of an uploaded external statement (01 §3.10 ExternalTransaction, 08 §5.1), before it is
 * stored under an upload.
 *
 * @param id the statement's own id ({@code id} column or key); {@code null} when it has none, and
 *     the ledger then assigns {@code ext_<uuidv7>}
 * @param amount the statement amount in major units, exactly as written
 */
public record ExternalRecord(
    @Nullable String id,
    BigDecimal amount,
    String currency,
    String reference,
    String description,
    Instant date) {}
