package com.jblink.ledger.persistence.entity;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of {@code ledger.external_transactions} (02 §2.13) as written for an upload; the upload
 * id, source and tenant are set per batch.
 *
 * @param amount major units, exactly as the statement wrote it
 */
public record ExternalTransactionRow(
    String id,
    BigDecimal amount,
    String reference,
    String currency,
    String description,
    Instant date) {}
