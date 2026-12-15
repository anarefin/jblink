package com.jblink.ledger.persistence.entity;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An external or internal transaction as a reconciliation run compares it (08 §5.3); missing texts
 * are {@code ""}.
 *
 * @param amount major units ({@code external_transactions.amount} or {@code transactions.amount})
 * @param date the statement date, or the internal {@code created_at} (Jblink compares that)
 */
public record ReconTransactionRow(
    String id,
    BigDecimal amount,
    Instant date,
    String currency,
    String description,
    String reference) {}
