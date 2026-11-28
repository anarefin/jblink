package com.jblink.ledger.persistence.entity;

import java.math.BigDecimal;
import java.time.Instant;

/** A row of {@code ledger.matches} (02 §2.13) for one run. */
public record ReconMatchRow(
    String externalTransactionId, String internalTransactionId, BigDecimal amount, Instant date) {}
